package com.smartexpensemanager.microservices;
public class RemoteServiceException extends RuntimeException {
    public RemoteServiceException() { super("A dependent service is temporarily unavailable"); }
}
