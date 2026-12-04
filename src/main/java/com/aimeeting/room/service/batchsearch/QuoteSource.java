package com.aimeeting.room.service.batchsearch;

/** Daily bars of another stock or index, price fields only (user's rule, 2026-12-05). */
public interface QuoteSource {
    DailySeries daily(String market, String code);
}
