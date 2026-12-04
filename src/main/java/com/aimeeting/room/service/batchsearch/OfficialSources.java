package com.aimeeting.room.service.batchsearch;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Allow-list and URL extraction for official source web pages.
 */
public final class OfficialSources {

    private static final Pattern URL_PATTERN = Pattern.compile("(?i)https?://[^\\s；;，,）)]+");

    private static final List<String> OFFICIAL_HOSTS = List.of(
            "gold.org",
            "federalreserve.gov",
            "newyorkfed.org",
            "treasury.gov",
            "bea.gov",
            "bls.gov",
            "dol.gov",
            "cftc.gov",
            "ecb.europa.eu",
            "ec.europa.eu",
            "umich.edu",
            "nbp.pl",
            "pbc.gov.cn",
            "safe.gov.cn",
            "sge.com.cn",
            "boj.or.jp",
            "cmegroup.com",
            "spdrgoldshares.com",
            "sec.gov",
            "hkexnews.hk"
    );

    private OfficialSources() {
    }

    public static Optional<String> firstOfficialUrl(String sourceField) {
        if (sourceField == null || sourceField.isBlank()) {
            return Optional.empty();
        }
        Matcher matcher = URL_PATTERN.matcher(sourceField);
        while (matcher.find()) {
            String url = matcher.group();
            String host = extractHost(url);
            if (host != null && isOfficialHost(host)) {
                return Optional.of(url);
            }
        }
        return Optional.empty();
    }

    private static boolean isOfficialHost(String host) {
        for (String allowed : OFFICIAL_HOSTS) {
            if (host.equals(allowed) || host.endsWith("." + allowed)) {
                return true;
            }
        }
        return false;
    }

    private static String extractHost(String url) {
        int schemeEnd = url.indexOf("://");
        if (schemeEnd < 0) {
            return null;
        }
        int start = schemeEnd + 3;
        int end = url.length();
        for (int i = start; i < url.length(); i++) {
            char c = url.charAt(i);
            if (c == '/' || c == '?' || c == '#') {
                end = i;
                break;
            }
        }
        String authority = url.substring(start, end);
        int at = authority.lastIndexOf('@');
        if (at >= 0) {
            authority = authority.substring(at + 1);
        }
        int colon = authority.lastIndexOf(':');
        if (colon >= 0) {
            authority = authority.substring(0, colon);
        }
        return authority.isEmpty() ? null : authority.toLowerCase(Locale.ROOT);
    }
}
