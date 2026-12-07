package com.example.questionnaire.lists;

import com.example.questionnaire.lists.RecipientListService.Member;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CsvRecipientParserTest {

    @Test
    void quotedCommasAndNewlinesBomAndCaseInsensitiveHeader() {
        String csv = "﻿Name,EMAIL,Company\r\n\"Doe, Jane\",jane@example.com,\"Acme\nCorp \"\"X\"\"\"\r\nSam,sam@example.com,\r\n";
        var r = CsvRecipientParser.parse(csv);
        assertThat(r.errors()).isEmpty();
        assertThat(r.members()).hasSize(2);
        assertThat(r.members().get(0).name()).isEqualTo("Doe, Jane");
        assertThat(r.members().get(0).email()).isEqualTo("jane@example.com");
        assertThat(r.members().get(0).attributes()).containsEntry("company", "Acme Corp \"X\"");
        assertThat(r.members().get(1).attributes()).isEmpty();
        assertThat(r.attributeKeys()).containsExactly("company");
    }

    @Test
    void extraColumnsBecomeAttributesAndHeaderNamesAreNormalised() {
        var r = CsvRecipientParser.parse("email,name,Job Role,segment\nA@x.org,A,Engineer,beta\n");
        assertThat(r.members().get(0).attributes()).containsEntry("job_role", "Engineer").containsEntry("segment", "beta");
    }

    @Test
    void dedupesByLowerCasedEmailKeepingTheFirst() {
        var r = CsvRecipientParser.parse("email,name\nA@x.org,First\na@X.org,Second\nb@x.org,B\n");
        assertThat(r.members()).extracting(Member::name).containsExactly("First", "B");
        assertThat(r.duplicates()).isEqualTo(1);
    }

    @Test
    void badEmailIsReportedByRowWithoutAbortingTheRest() {
        var r = CsvRecipientParser.parse("email,name\nok@x.org,Ok\nnot-an-email,Bad\n\nalso@x.org,Fine\n");
        assertThat(r.members()).hasSize(2);
        assertThat(r.errors()).hasSize(1);
        assertThat(r.errors().get(0).line()).isEqualTo(3);
    }

    @Test
    void headerlessFilesAreEmailThenName() {
        var r = CsvRecipientParser.parse("a@x.org,Alice\nb@x.org\n");
        assertThat(r.members()).hasSize(2);
        assertThat(r.members().get(0).name()).isEqualTo("Alice");
    }

    @Test
    void the1001stAddressIsRefused() {
        StringBuilder ok = new StringBuilder("email\n");
        for (int i = 0; i < RecipientListService.MAX_ENTRIES; i++) ok.append("u").append(i).append("@example.com\n");
        assertThat(CsvRecipientParser.parse(ok.toString()).members()).hasSize(RecipientListService.MAX_ENTRIES);
        String tooMany = ok + "extra@example.com\n";
        assertThatThrownBy(() -> CsvRecipientParser.parse(tooMany)).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("at most");
    }

    @Test
    void badAttributeColumnsAndLongValuesAreRejected() {
        assertThatThrownBy(() -> CsvRecipientParser.parse("email,na;me\na@x.org,x\n")).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> CsvRecipientParser.parse("email," + "c1,c2,c3,c4,c5,c6,c7,c8,c9,c10,c11,c12,c13,c14,c15,c16,c17,c18,c19,c20,c21" + "\na@x.org\n"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("at most 20");
        var r = CsvRecipientParser.parse("email,note\na@x.org," + "x".repeat(201) + "\nb@x.org,short\n");
        assertThat(r.members()).hasSize(1);
        assertThat(r.errors()).hasSize(1);
    }

    @Test
    void missingEmailColumnInAHeaderIsAnError() {
        // a header-looking first row without an email column is read as data and every row fails on the address
        var r = CsvRecipientParser.parse("name,company\nAnn,Acme\n");
        assertThat(r.members()).isEmpty();
        assertThat(r.errors()).isNotEmpty();
    }
}
