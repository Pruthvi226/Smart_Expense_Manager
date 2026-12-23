package com.smartexpensemanager.dto.response;

public class AuthResponse {
    private String token;
    private String refreshToken;
    private String tokenType = "Bearer";
    private UserResponse user;
    private String sessionId;
    public String getSessionId() { return sessionId; }
    public void setSessionId(String sessionId) { this.sessionId = sessionId; }

    public AuthResponse() {}
    public AuthResponse(String token, String refreshToken, String tokenType, UserResponse user) {
        this.token = token;
        this.refreshToken = refreshToken;
        this.tokenType = tokenType != null ? tokenType : "Bearer";
        this.user = user;
    }

    public String getToken() { return token; }
    public void setToken(String token) { this.token = token; }
    @com.fasterxml.jackson.annotation.JsonIgnore
    public String getRefreshToken() { return refreshToken; }
    public void setRefreshToken(String refreshToken) { this.refreshToken = refreshToken; }
    public String getTokenType() { return tokenType; }
    public void setTokenType(String tokenType) { this.tokenType = tokenType; }
    public UserResponse getUser() { return user; }
    public void setUser(UserResponse user) { this.user = user; }

    public static AuthResponseBuilder builder() { return new AuthResponseBuilder(); }
    public static class AuthResponseBuilder {
        private String sessionId;
        public AuthResponseBuilder sessionId(String value) { this.sessionId = value; return this; }
        private String token;
        private String refreshToken;
        private String tokenType = "Bearer";
        private UserResponse user;

        public AuthResponseBuilder token(String token) { this.token = token; return this; }
        public AuthResponseBuilder refreshToken(String refreshToken) { this.refreshToken = refreshToken; return this; }
        public AuthResponseBuilder tokenType(String tokenType) { this.tokenType = tokenType; return this; }
        public AuthResponseBuilder user(UserResponse user) { this.user = user; return this; }
        public AuthResponse build() {
            AuthResponse response = new AuthResponse(token, refreshToken, tokenType, user);
            response.setSessionId(sessionId);
            return response;
        }
    }
}
