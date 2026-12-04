package com.aimeeting.room.service.batchsearch;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

class OfficialDataParsersTest {

    @Test
    void parsesTreasuryRealAndNominalCsvs() {
        Map<LocalDate, Map<String, Double>> real = TreasuryCsv.parse(BatchSearchFixtures.read("treasury-real-2026.csv"));
        assertEquals(2.91, real.get(LocalDate.of(2026, 12, 2)).get("10 YR"), 1e-6);
        assertEquals(2.42, real.get(LocalDate.of(2026, 9, 3)).get("10 YR"), 1e-6);

        Map<LocalDate, Map<String, Double>> nominal = TreasuryCsv.parse(BatchSearchFixtures.read("treasury-nominal-2026.csv"));
        assertEquals(4.86, nominal.get(LocalDate.of(2026, 12, 2)).get("2 Yr"), 1e-6);
        assertEquals(5.07, nominal.get(LocalDate.of(2026, 12, 2)).get("10 Yr"), 1e-6);
    }

    @Test
    void parsesCftcGoldJson() {
        Map<LocalDate, CftcRow> byDate = CftcGold.parse(BatchSearchFixtures.read("cftc-gold-2026h2.json")).stream()
                .collect(Collectors.toMap(CftcRow::reportDate, Function.identity()));

        CftcRow nov24 = byDate.get(LocalDate.of(2026, 11, 24));
        assertEquals(122882L, nov24.managedMoneyLong());
        assertEquals(21471L, nov24.managedMoneyShort());
        assertEquals(373563L, nov24.openInterest());

        CftcRow aug25 = byDate.get(LocalDate.of(2026, 8, 25));
        assertEquals(159819L, aug25.managedMoneyLong());
        assertEquals(15072L, aug25.managedMoneyShort());
    }

    @Test
    void parsesBlsSeriesJson() {
        Map<YearMonth, Double> unemployment = BlsSeries.parse(BatchSearchFixtures.read("bls-LNS14000000.json"));
        assertEquals(4.1, unemployment.get(YearMonth.of(2026, 10)), 1e-6);

        Map<YearMonth, Double> payroll = BlsSeries.parse(BatchSearchFixtures.read("bls-CES0000000001.json"));
        assertEquals(159293.0, payroll.get(YearMonth.of(2026, 10)), 1e-6);
        assertEquals(159128.0, payroll.get(YearMonth.of(2026, 9)), 1e-6);
    }
}
