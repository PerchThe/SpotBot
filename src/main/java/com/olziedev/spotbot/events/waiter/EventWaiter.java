package com.olziedev.spotbot.events.waiter;

import com.olziedev.spotbot.SpotBot;
import net.dv8tion.jda.api.events.Event;
import net.dv8tion.jda.api.events.GenericEvent;
import net.dv8tion.jda.api.events.ShutdownEvent;
import net.dv8tion.jda.api.hooks.EventListener;
import net.dv8tion.jda.api.hooks.SubscribeEvent;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;

public class EventWaiter implements EventListener {

    private final Map<Class<?>, Set<OlzieWaitingEvent>> waitingEvents;
    private final ScheduledExecutorService threadpool;

    public EventWaiter() {
        this.waitingEvents = new ConcurrentHashMap<>();
        this.threadpool = Executors.newSingleThreadScheduledExecutor();

        SpotBot.getJDA().addEventListener(this);
    }

    public <E extends Event> CancelWaiter waitEvent(Class<E> classType, Predicate<E> condition, Consumer<E> action) {
        return this.waitEvent(classType, condition, action, -1, null, null);
    }

    public <E extends Event> CancelWaiter waitEvent(Class<E> classType, Predicate<E> condition, Consumer<E> action, long timeout, TimeUnit unit, Runnable runnable) {
        OlzieWaitingEvent<E> olzieWaitingEvent = new OlzieWaitingEvent<>(condition, action);
        Set<OlzieWaitingEvent> set = waitingEvents.computeIfAbsent(classType, c -> ConcurrentHashMap.newKeySet());

        set.add(olzieWaitingEvent);
        if (timeout > 0 && unit != null) {
            threadpool.schedule(() -> {
                if (set.remove(olzieWaitingEvent) && runnable != null) {
                    runnable.run();
                }
            }, timeout, unit);
        }
        return new CancelWaiter(set, olzieWaitingEvent);
    }

    @Override
    @SubscribeEvent
    @SuppressWarnings({"unchecked", "rawtypes"})
    public final void onEvent(GenericEvent event) {
        Class c = event.getClass();

        while (c != null) {
            Set<OlzieWaitingEvent> set = waitingEvents.get(c);
            if (set != null && !set.isEmpty()) {
                for (OlzieWaitingEvent waiter : set.toArray(new OlzieWaitingEvent[0])) {
                    try {
                        if (waiter.condition.test(event)) {
                            if (set.remove(waiter) && waiter.action != null) {
                                waiter.action.accept(event);
                            }
                        }
                    } catch (Throwable ex) {
                        ex.printStackTrace();
                    }
                }
            }
            if (event instanceof ShutdownEvent) {
                threadpool.shutdown();
            }
            c = c.getSuperclass();
        }
    }

    public static class CancelWaiter {

        private final Set<OlzieWaitingEvent> set;
        private final OlzieWaitingEvent<?> olzieWaitingEvent;

        public CancelWaiter(Set<OlzieWaitingEvent> set, OlzieWaitingEvent<?> olzieWaitingEvent) {
            this.set = set;
            this.olzieWaitingEvent = olzieWaitingEvent;
        }

        public void cancel() {
            set.remove(olzieWaitingEvent);
        }
    }
}
