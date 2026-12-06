package com.example.questionnaire.security;

import com.example.questionnaire.repository.LocalAccountRepository;
import org.springframework.context.annotation.Conditional;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Component;

import java.util.Locale;

@Component
@Conditional(AuthModes.LocalOn.class)
public class LocalAccountUserDetailsService implements UserDetailsService {

    private final LocalAccountRepository accounts;

    public LocalAccountUserDetailsService(LocalAccountRepository accounts) {
        this.accounts = accounts;
    }

    @Override
    public UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
        return accounts.findByUsername(username == null ? "" : username.trim().toLowerCase(Locale.ROOT))
                .map(LocalUser::new)
                .orElseThrow(() -> new UsernameNotFoundException("no such account"));
    }
}
