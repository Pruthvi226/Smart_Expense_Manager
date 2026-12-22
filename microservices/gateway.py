"""Public edge. Identity verification precedes every financial-domain call.

The gateway forwards only allowlisted API resources and selected headers.
No caller-specified actor ID or internal token is propagated.
"""
from contextlib import asynccontextmanager
import json
import os
from uuid import uuid4
import asyncio
import time
import httpx
from gemini_copilot import Gemini
from fastapi import FastAPI, Request, HTTPException
from fastapi.responses import Response, JSONResponse

IDENTITY = frozenset(("auth", "users", "admin", "notifications"))
LEDGER = frozenset(("expenses", "incomes", "categories", "budgets", "planning", "dashboard", "analytics", "ai"))
EXPORT_FIELDS = frozenset(("expenses","incomes","budgets","accounts","goals","recurringTransactions","transfers","goalContributions","recurringExecutions","categories"))
MAX_BODY = 1024 * 1024

def create_app(identity=None, ledger=None, token=None, transport=None, analytics=None, notifications=None, gemini_transport=None):
    gemini = Gemini(gemini_transport)
    identity=(identity or os.environ.get("IDENTITY_URL","http://identity:10000")).rstrip("/")
    ledger=(ledger or os.environ.get("LEDGER_URL","http://ledger:10000")).rstrip("/")
    analytics=(analytics or os.environ.get("ANALYTICS_URL","http://analytics:8000")).rstrip("/")
    notifications=(notifications or os.environ.get("NOTIFICATIONS_URL","http://notifications:8000")).rstrip("/")
    token=token or os.environ.get("SEM_GATEWAY_TOKEN","")
    if len(token)<32:
        raise RuntimeError("A dedicated gateway token of at least 32 characters is required")

    @asynccontextmanager
    async def lifespan(app):
        async with httpx.AsyncClient(timeout=httpx.Timeout(12.0,connect=2.0),transport=transport,
                                     follow_redirects=False,limits=httpx.Limits(max_connections=48,max_keepalive_connections=24)) as client:
            app.state.http=client
            yield

    app=FastAPI(title="SEM Distributed Gateway",docs_url=None,redoc_url=None,openapi_url=None,lifespan=lifespan)

    @app.exception_handler(HTTPException)
    async def api_error(request,exc):
        return JSONResponse({"status":exc.status_code,"message":str(exc.detail)},status_code=exc.status_code,headers=exc.headers)

    # Bounded single-instance stage limiter. The anonymous key is the actual
    # connecting peer, never an arbitrary client-supplied forwarding header.
    windows={}
    def limit(key,maximum):
        now=int(time.monotonic()//60)
        # No unbounded memory growth from attacker-selected keys.
        if len(windows)>4096:
            for k,(old,count) in list(windows.items()):
                if old!=now: windows.pop(k,None)
            if len(windows)>4096 and key not in windows:
                raise HTTPException(429,"Request limit reached",headers={"Retry-After":"60"})
        epoch,count=windows.get(key,(now,0))
        count=count+1 if epoch==now else 1
        windows[key]=(now,count)
        if count>maximum: raise HTTPException(429,"Request limit reached",headers={"Retry-After":"60"})

    async def call(method,url,headers=None,query=None,body=None):
        try:
            response=await app.state.http.request(method,url,headers=headers,params=query,content=body)
        except (httpx.TimeoutException,httpx.RequestError):
            raise HTTPException(503,"A dependent service is temporarily unavailable")
        # No redirects from private services may address a browser or change origin.
        if response.is_redirect:
            raise HTTPException(502,"Unexpected dependent-service response")
        return response

    def reply(upstream, correlation):
        headers={"X-Correlation-ID":correlation,"X-Content-Type-Options":"nosniff",
                 "X-Frame-Options":"DENY","Referrer-Policy":"strict-origin-when-cross-origin"}
        for name in ("content-type","content-disposition","cache-control","etag","last-modified","expires","content-security-policy","retry-after"):
            if name in upstream.headers: headers[name]=upstream.headers[name]
        return Response(upstream.content,status_code=upstream.status_code,headers=headers)

    async def body_bytes(request):
        chunks=[]; size=0
        async for chunk in request.stream():
            size+=len(chunk)
            if size>MAX_BODY: raise HTTPException(413,"Request is too large")
            chunks.append(chunk)
        return b"".join(chunks)

    async def authenticated_actor(headers):
        if not headers.get("Authorization","").startswith("Bearer "):
            raise HTTPException(401,"Please sign in")
        response=await call("GET",identity+"/api/v1/users/profile",headers={"Authorization":headers["Authorization"]})
        if response.status_code in (401,403): raise HTTPException(response.status_code,"Authentication rejected")
        if response.status_code!=200: raise HTTPException(503,"Identity service unavailable")
        try:
            actor=response.json()["data"]["id"]
            if type(actor) is not int or not 0<actor<=9223372036854775807: raise ValueError
        except (KeyError,ValueError,TypeError): raise HTTPException(502,"Invalid identity response")
        return actor

    @app.get("/health")
    async def health(): return {"status":"UP"}

    @app.get("/actuator/health/readiness")
    async def readiness():
        targets=[identity+"/actuator/health/readiness",ledger+"/actuator/health/readiness",analytics+"/health",notifications+"/health"]
        async def healthy(url):
            try:
                result=await call("GET",url)
                return result.status_code==200
            except HTTPException: return False
        checks=await asyncio.gather(*(healthy(url) for url in targets))
        return JSONResponse({"status":"UP" if all(checks) else "DOWN",
            "components":dict(zip(("identity","ledger","analytics","notifications"),["UP" if x else "DOWN" for x in checks]))},
            status_code=200 if all(checks) else 503)

    @app.api_route("/{route:path}",methods=["GET","HEAD","POST","PUT","PATCH","DELETE","OPTIONS"])
    async def dispatch(route:str,request:Request):
        if any(x in ("..",".") for x in route.split("/")) or "//" in route or "\\" in route or "%" in route:
            raise HTTPException(400,"Invalid path")
        path="/"+route
        correlation=str(uuid4())
        # Never trust arbitrary inbound X-SEM-* fields, cookies or forwarding headers.
        headers={"X-Correlation-ID":correlation,"Accept":"application/json"}
        for name in ("Authorization","Content-Type","Idempotency-Key"):
            if name in request.headers: headers[name]=request.headers[name]
        payload=await body_bytes(request)
        query=list(request.query_params.multi_items())
        if path.startswith("/api/"):
            limit(("edge",request.client.host if request.client else "unknown"),1200)
            parts=route.split("/")
            segment=parts[2] if len(parts)>2 and parts[1]=="v1" else parts[1] if len(parts)>1 else ""
            if segment not in IDENTITY|LEDGER:
                raise HTTPException(404,"Unknown API resource")
            normalized=route[len("api/v1/"):] if route.startswith("api/v1/") else route[len("api/"):]
            if normalized=="users/export" and request.method=="GET":
                actor=await authenticated_actor(headers)
                archive=await call("GET",identity+"/api/v1/users/export",headers=headers)
                if archive.status_code!=200: return reply(archive,correlation)
                private={"X-SEM-Gateway-Token":token,"X-SEM-Actor":str(actor),"X-Correlation-ID":correlation}
                finances=await call("GET",ledger+"/api/internal/v1/ledger/export",headers=private)
                if finances.status_code!=200: raise HTTPException(503,"Financial export temporarily unavailable")
                try:
                    result=archive.json(); owned=finances.json()
                    if not isinstance(result,dict) or not EXPORT_FIELDS.issubset(owned): raise ValueError
                    result.update({k:owned[k] for k in EXPORT_FIELDS})
                except (TypeError,ValueError,KeyError): raise HTTPException(502,"Invalid export response")
                return JSONResponse(result,headers={"Content-Disposition":'attachment; filename="smart-expense-account-export.json"',
                    "Cache-Control":"no-store","X-Correlation-ID":correlation})
            if segment in IDENTITY:
                if segment=="auth":
                    limit(("auth",request.client.host if request.client else "unknown"),60)
                result=await call(request.method,identity+path,headers=headers,query=query,body=payload)
                if normalized=="users/account" and request.method=="DELETE" and result.status_code==200:
                    try:
                        data=result.json()
                        if not isinstance(data,dict): raise ValueError
                    except (ValueError,TypeError):
                        raise HTTPException(502,"Invalid identity response")
                    data["message"]="Account access removed; distributed erasure queued for delivery."
                    return JSONResponse(data,headers={"Cache-Control":"no-store","X-Correlation-ID":correlation})
                return reply(result,correlation)
            actor=await authenticated_actor(headers)
            limit(("actor",actor),180)
            private={k:v for k,v in headers.items() if k!="Authorization"}
            private.update({"X-SEM-Gateway-Token":token,"X-SEM-Actor":str(actor)})
            if normalized == "ai/capabilities" and request.method == "GET":
                return JSONResponse({"gemini": gemini.enabled}, headers={"Cache-Control": "no-store"})
            if normalized == "ai/query" and request.method == "POST":
                try:
                    data = json.loads(payload)
                    question = data["query"]
                    if type(question) is not str or not question.strip() or len(question) > 500:
                        raise ValueError
                    if type(data.get("useGemini", False)) is not bool:
                        raise ValueError
                except (KeyError, ValueError, TypeError, RecursionError):
                    raise HTTPException(400, "Enter a question of 1 to 500 characters")
                cloud = data.get("useGemini", False)
                if cloud:
                    try:
                        limit(("gemini", actor), 5)
                    except HTTPException:
                        proposal = None
                    else:
                        proposal = await gemini.interpret(question)
                    if proposal:
                        # Only a fresh, user-confirmed local POST can execute this interpretation.
                        return JSONResponse({"query": question, "mode": "GEMINI_PREVIEW",
                            "answer": "Check the filters and period before calculating.",
                            "proposedQuery": proposal, "insights": []},
                            headers={"Cache-Control": "no-store", "X-Correlation-ID": correlation})
                private["Content-Type"] = "application/json"
                result = await call("POST", ledger+path, headers=private,
                                    body=json.dumps({"query": question}).encode())
                if cloud and result.status_code == 200:
                    answer = result.json()
                    answer["mode"] = "LOCAL_FALLBACK"
                    return JSONResponse(answer, headers={"Cache-Control": "no-store", "X-Correlation-ID": correlation})
                return reply(result, correlation)
            return reply(await call(request.method,ledger+path,headers=private,query=query,body=payload),correlation)
        if path.startswith(("/internal","/actuator","/api")): raise HTTPException(404,"Unknown public route")
        if request.method not in ("GET","HEAD"): raise HTTPException(405,"Method not allowed")
        # Existing React/Nginx assets and SPA routes; browser remains same-origin.
        return reply(await call(request.method,identity+path,query=query,headers={"Accept":request.headers.get("Accept","*/*")}),correlation)

    return app

def app_factory():
    return create_app()
