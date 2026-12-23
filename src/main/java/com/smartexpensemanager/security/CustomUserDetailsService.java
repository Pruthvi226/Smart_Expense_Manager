package com.smartexpensemanager.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.smartexpensemanager.repository.UserRepository;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

@Service
public class CustomUserDetailsService implements UserDetailsService {

    private static final Logger log = LoggerFactory.getLogger(CustomUserDetailsService.class);

    private final UserRepository userRepository;

    private final com.smartexpensemanager.repository.RefreshTokenRepository sessions;
    private record State(Long id, String email, String role) {}
    // Never cache session validity, lock status or credentials.
    private final org.springframework.util.ConcurrentLruCache<State, UserPrincipal> principals =
            new org.springframework.util.ConcurrentLruCache<>(1024, state -> new UserPrincipal(
                    state.id(), state.email(), null, true, java.util.List.of(
                    new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_" + state.role()))));

    public UserPrincipal activePrincipal(Long userId, String sid) {
        var account = sessions.active(sid, userId, java.time.Instant.now())
                .orElseThrow(() -> new UsernameNotFoundException("Inactive session"));
        return principals.get(new State(userId, account.getEmail(), account.getRole()));
    }

    public CustomUserDetailsService(UserRepository userRepository,
                                    com.smartexpensemanager.repository.RefreshTokenRepository sessions) {
        this.sessions = sessions;
        this.userRepository = userRepository;
    }

    @Override
    public UserDetails loadUserByUsername(String email) throws UsernameNotFoundException {
        var user = userRepository.findByEmail(email)
                .orElseThrow(() -> new UsernameNotFoundException("User not found with email: " + email));
        return UserPrincipal.create(user);
    }

    public UserDetails loadUserById(Long id) {
        var user = userRepository.findById(id)
                .orElseThrow(() -> new UsernameNotFoundException("User not found with id: " + id));
        return UserPrincipal.create(user);
    }
}
