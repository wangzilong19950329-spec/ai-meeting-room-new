package com.aimeeting.room.service.batchsearch;

/** Why a fetch plan cannot be executed; the message is shown in the fact note. */
public class PlanException extends RuntimeException {
    public PlanException(String message) {
        super(message);
    }
}
