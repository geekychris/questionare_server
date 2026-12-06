package com.example.questionnaire.security;

import com.example.questionnaire.model.LocalAccount;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.userdetails.User;

/** A signed-in local account; carries the account id so the profile and campaign ownership are stable across renames. */
public class LocalUser extends User {

    private final String accountId;

    public LocalUser(LocalAccount a) {
        super(a.getUsername(), a.getPasswordHash(), a.isEnabled(), true, true, true,
                AuthorityUtils.createAuthorityList(a.roleList().stream().map(r -> "ROLE_" + r).toArray(String[]::new)));
        this.accountId = a.getId();
    }

    public String accountId() {
        return accountId;
    }

    /** The id used as the user's {@code sub}. */
    public String sub() {
        return "local:" + accountId;
    }
}
