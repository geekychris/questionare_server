package com.example.questionnaire.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OidcSettingsTest {

    private static OidcSettings s(String issuer, String back, String id, String secret, String file,
                                  String scopes, String claim, String map) {
        return new OidcSettings(issuer, back, id, secret, file, scopes, claim, map);
    }

    private static OidcSettings ok() {
        return s("https://auth.example.com", null, "q", "s", null, null, null, null);
    }

    @Test
    void defaults() {
        OidcSettings d = ok();
        assertThat(d.scopeList()).containsExactly("openid", "profile", "email");
        assertThat(d.rolesClaimName()).isEqualTo("roles");
        assertThat(d.roleMapping()).isEmpty();
        assertThat(OidcSettings.REGISTRATION_ID).isEqualTo("oidc");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "openid profile|openid,profile",
            "openid,profile  email|openid,profile,email",
            " openid ,groups |openid,groups",
            "profile openid openid|profile,openid"})
    void scopesSplitOnSpaceOrComma(String raw, String expected) {
        assertThat(s("https://a", null, "q", "s", null, raw, null, null).scopeList())
                .isEqualTo(List.of(expected.split(",")));
    }

    @Test
    void scopesMustIncludeOpenid() {
        assertThatThrownBy(() -> s("https://a", null, "q", "s", null, "profile email", null, null).validate())
                .hasMessageContaining("openid");
    }

    @Test
    void roleMapParsesAndRejectsBadValues() {
        assertThat(s("https://a", null, "q", "s", null, null, null, "Staff=admin, editors = creator,,viewers=respondent").roleMapping())
                .containsExactly(Map.entry("staff", "ADMIN"), Map.entry("editors", "CREATOR"), Map.entry("viewers", "RESPONDENT"));
        for (String bad : List.of("staff", "staff=boss", "=admin", "staff=")) {
            assertThatThrownBy(() -> s("https://a", null, "q", "s", null, null, null, bad).validate())
                    .as(bad).hasMessageContaining("OIDC_ROLE_MAP");
        }
    }

    @Test
    void issuerNeedsClientIdAndSecret() {
        assertThatThrownBy(() -> s("https://a", null, "", "s", null, null, null, null).validate())
                .hasMessageContaining("OIDC_CLIENT_ID");
        assertThatThrownBy(() -> s("https://a", null, "q", "", null, null, null, null).validate())
                .hasMessageContaining("OIDC_CLIENT_SECRET");
        assertThatCode(() -> ok().validate()).doesNotThrowAnyException();
    }

    @Test
    void emptyIssuerIsStandalone() {
        OidcSettings standalone = s("", null, "", "", null, null, null, null);
        assertThat(standalone.enabled()).isFalse();
        assertThatCode(standalone::validate).doesNotThrowAnyException();
        assertThat(AuthModes.local(standalone, false)).isTrue();
    }

    @Test
    void secretFromFileAndEnvWins(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("secret");
        Files.writeString(f, "from-file\n");
        assertThat(s("https://a", null, "q", "", f.toString(), null, null, null).resolvedClientSecret()).isEqualTo("from-file");
        assertThat(s("https://a", null, "q", "from-env", f.toString(), null, null, null).resolvedClientSecret()).isEqualTo("from-env");
        assertThatThrownBy(() -> s("https://a", null, "q", "", dir.resolve("missing").toString(), null, null, null).resolvedClientSecret())
                .hasMessageContaining("OIDC_CLIENT_SECRET_FILE");
    }

    @Test
    void backchannelDefaultsToTheIssuer() {
        OidcSettings x = s("https://auth.example.com/", null, "q", "s", null, null, null, null);
        assertThat(x.issuerBase()).isEqualTo("https://auth.example.com");
        assertThat(x.backchannelBase()).isEqualTo("https://auth.example.com");
        assertThat(s("https://auth.example.com", "https://auth.example.com:8443", "q", "s", null, null, null, null).backchannelBase())
                .isEqualTo("https://auth.example.com:8443");
    }

    @Test
    void localLoginRules() {
        assertThat(AuthModes.local(ok(), false)).isFalse();
        assertThat(AuthModes.local(ok(), true)).isTrue();
        assertThat(AuthModes.oidc(ok())).isTrue();
    }
}
