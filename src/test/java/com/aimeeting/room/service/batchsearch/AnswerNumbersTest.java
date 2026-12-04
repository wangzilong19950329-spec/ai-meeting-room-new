package com.aimeeting.room.service.batchsearch;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class AnswerNumbersTest {

    @Test
    void extractsFirstNumberAcrossFormats() {
        assertEquals(-43336.0, AnswerNumbers.first("-43,336（101,411 − 144,747 = -43,336）"));
        assertEquals(1.09, AnswerNumbers.first("1.09（精确值 1.0949倍）"));
        assertEquals(49.0, AnswerNumbers.first("+49"));
        assertEquals(-19.0, AnswerNumbers.first("−19"));
        assertEquals(196000.0, AnswerNumbers.first("196,000"));
        assertNull(AnswerNumbers.first("查不到"));
    }
}
