package com.example.questionnaire.events;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** The salt for respondent pseudonyms (WAREHOUSE_PSEUDONYM_SALT or WAREHOUSE_PSEUDONYM_SALT_FILE). */
@Component
@ConfigurationProperties(prefix = "app.pseudonym")
public class PseudonymProperties {

    private String salt = "";
    private String saltFile = "";

    public String getSalt() { return salt; }
    public void setSalt(String salt) { this.salt = salt == null ? "" : salt.trim(); }
    public String getSaltFile() { return saltFile; }
    public void setSaltFile(String saltFile) { this.saltFile = saltFile == null ? "" : saltFile.trim(); }
}
