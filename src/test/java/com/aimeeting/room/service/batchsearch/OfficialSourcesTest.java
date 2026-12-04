package com.aimeeting.room.service.batchsearch;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

class OfficialSourcesTest {

    @Test
    void recognizesOfficialHosts() {
        assertEquals(
                Optional.of("https://www.gold.org/goldhub/research/q3"),
                OfficialSources.firstOfficialUrl("https://www.gold.org/goldhub/research/q3"));
        assertEquals(
                Optional.of("https://gold.org/data"),
                OfficialSources.firstOfficialUrl("https://gold.org/data"));
        assertEquals(
                Optional.of("https://apps.bea.gov/itable/index.html"),
                OfficialSources.firstOfficialUrl("https://apps.bea.gov/itable/index.html"));
        assertEquals(
                Optional.of("https://www.sca.isr.umich.edu/"),
                OfficialSources.firstOfficialUrl("https://www.sca.isr.umich.edu/"));
    }

    @Test
    void rejectsNonOfficialHosts() {
        assertEquals(Optional.empty(), OfficialSources.firstOfficialUrl("https://portfolio-terminal.com/quote"));
        assertEquals(Optional.empty(), OfficialSources.firstOfficialUrl("https://fred.stlouisfed.org/series/T10YIE"));
        assertEquals(Optional.empty(), OfficialSources.firstOfficialUrl("https://goldprice.org.example.com/spot"));
        assertEquals(Optional.empty(), OfficialSources.firstOfficialUrl("https://notgold.org/report"));
    }

    @Test
    void picksFirstOfficialUrlAfterNonOfficialUrls() {
        String field = "https://portfolio-terminal.com/x ；https://fred.stlouisfed.org/series/A，"
                + "https://www.gold.org/goldhub/data）";
        assertEquals(
                Optional.of("https://www.gold.org/goldhub/data"),
                OfficialSources.firstOfficialUrl(field));
    }

    @Test
    void returnsEmptyWhenFieldHasNoUrl() {
        assertEquals(Optional.empty(), OfficialSources.firstOfficialUrl("无公开直链"));
        assertEquals(Optional.empty(), OfficialSources.firstOfficialUrl(""));
        assertEquals(Optional.empty(), OfficialSources.firstOfficialUrl(null));
    }
}
