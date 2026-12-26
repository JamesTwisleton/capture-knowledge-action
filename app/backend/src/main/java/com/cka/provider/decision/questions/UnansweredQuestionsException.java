package com.cka.provider.decision.questions;

/**
 * The model could not be asked, or did not answer what it was asked. The message is safe to log: it
 * holds no credential, and nothing the model or the meeting said.
 */
public class UnansweredQuestionsException extends RuntimeException {

    public UnansweredQuestionsException(String message) {
        super(message);
    }

    public UnansweredQuestionsException(String message, Throwable cause) {
        super(message, cause);
    }
}
