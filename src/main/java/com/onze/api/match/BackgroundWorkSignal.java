package com.onze.api.match;

import java.util.concurrent.atomic.AtomicLong;

import org.springframework.stereotype.Component;

/** An in-memory revision: checking for work must never borrow a database connection. */
@Component
public class BackgroundWorkSignal {

    private final AtomicLong revision = new AtomicLong();

    public long revision() {
        return revision.get();
    }

    public void changed() {
        revision.incrementAndGet();
    }
}
