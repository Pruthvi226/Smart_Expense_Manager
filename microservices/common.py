"""Private service authentication; public clients never receive this credential."""
import hmac
import os
from fastapi import Header, HTTPException

def require_token(authorization: str = Header(default="")):
    token = os.environ.get("APP_MICROSERVICES_TOKEN", "")
    if len(token) < 32:
        raise HTTPException(503, "Internal authentication not configured")
    if not hmac.compare_digest(authorization.encode(), ("Bearer " + token).encode()):
        raise HTTPException(401, "Unauthorized")
