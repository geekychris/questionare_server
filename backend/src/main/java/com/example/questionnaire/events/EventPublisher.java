package com.example.questionnaire.events;

/** Sends one outbox event to the bus. Throws on any failure; the dispatcher retries. */
public interface EventPublisher {

    void publish(EventOutbox event) throws Exception;

    /** False for the placeholder used when no bus is configured. */
    default boolean configured() {
        return true;
    }

    /** What this publisher does not do: used when no bus is configured. */
    EventPublisher NONE = new EventPublisher() {
        @Override public void publish(EventOutbox event) { throw new IllegalStateException("no event bus configured"); }
        @Override public boolean configured() { return false; }
    };
}
