package io.github.erkutoguz.webhookrelay.outbox;

public interface OutboxDispatcher {
    void dispatch(OutboxEvent event);
}
