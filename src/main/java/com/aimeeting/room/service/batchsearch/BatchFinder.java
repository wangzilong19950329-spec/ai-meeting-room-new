package com.aimeeting.room.service.batchsearch;

/**
 * Executes a single batch search prompt against an underlying LLM/search runner.
 */
public interface BatchFinder {

    String run(String prompt);
}
