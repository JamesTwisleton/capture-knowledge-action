package com.cka.core;

/**
 * Who decided something: CKA itself, a named human, or an assistant acting for one (PRD 7.8, 9.3, T18).
 *
 * <p>One type rather than a string, because the two halves only make sense together. A human
 * decision with nobody's name against it is a decision nobody can be held to — and it is
 * precisely the human ones the trust ramp counts (PRD 9.2) and the front end shows back.
 *
 * @param kind whether the system, a person or an assistant decided
 * @param name who, for a human; whom it acts for, for an assistant; {@code null} for the system, which has no name
 */
public record Decider(Kind kind, String name) {

    public enum Kind {
        SYSTEM,
        HUMAN,
        /** Whoever it acts for may not have meant it, so it may do less, and calibration and the trust score leave it out. */
        ASSISTANT
    }

    private static final Decider SYSTEM = new Decider(Kind.SYSTEM, null);

    public Decider {
        if (kind != Kind.SYSTEM && name == null) {
            throw new IllegalArgumentException("a human or assistant decider needs a name");
        }
        if (kind == Kind.SYSTEM && name != null) {
            throw new IllegalArgumentException("the system decider has no name, but was given \"" + name + "\"");
        }
    }

    /** CKA decided, with no human involved — an automatic comment, or any pipeline step. */
    public static Decider system() {
        return SYSTEM;
    }

    public static Decider human(String name) {
        return new Decider(Kind.HUMAN, name);
    }

    public static Decider assistantFor(String name) {
        return new Decider(Kind.ASSISTANT, name);
    }

    public boolean isAssistant() {
        return kind == Kind.ASSISTANT;
    }

    /** As people read it, after "accepted by"; {@code null} for the system. */
    public String inWords() {
        return isAssistant() ? "an assistant for " + name : name;
    }
}
