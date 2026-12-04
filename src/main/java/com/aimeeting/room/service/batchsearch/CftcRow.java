package com.aimeeting.room.service.batchsearch;

import java.time.LocalDate;
import java.util.Objects;

/**
 * Single weekly row from the CFTC disaggregated COT gold futures-only report.
 */
public final class CftcRow {

    private final LocalDate reportDate;
    private final long managedMoneyLong;
    private final long managedMoneyShort;
    private final long openInterest;

    public CftcRow(LocalDate reportDate, long managedMoneyLong, long managedMoneyShort, long openInterest) {
        this.reportDate = reportDate;
        this.managedMoneyLong = managedMoneyLong;
        this.managedMoneyShort = managedMoneyShort;
        this.openInterest = openInterest;
    }

    public LocalDate reportDate() {
        return reportDate;
    }

    public long managedMoneyLong() {
        return managedMoneyLong;
    }

    public long managedMoneyShort() {
        return managedMoneyShort;
    }

    public long openInterest() {
        return openInterest;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof CftcRow)) {
            return false;
        }
        CftcRow cftcRow = (CftcRow) o;
        return managedMoneyLong == cftcRow.managedMoneyLong
                && managedMoneyShort == cftcRow.managedMoneyShort
                && openInterest == cftcRow.openInterest
                && Objects.equals(reportDate, cftcRow.reportDate);
    }

    @Override
    public int hashCode() {
        return Objects.hash(reportDate, managedMoneyLong, managedMoneyShort, openInterest);
    }

    @Override
    public String toString() {
        return "CftcRow{"
                + "reportDate=" + reportDate
                + ", managedMoneyLong=" + managedMoneyLong
                + ", managedMoneyShort=" + managedMoneyShort
                + ", openInterest=" + openInterest
                + '}';
    }
}
