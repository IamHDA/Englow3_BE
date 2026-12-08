package com.englow3.shared.persistence;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

import org.springframework.stereotype.Component;

import jakarta.annotation.PreDestroy;

@Component
public class ParallelReads {

    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public <T> Read<T> fork(Supplier<T> query) {
        return new Read<>(CompletableFuture.supplyAsync(query, executor));
    }

    @PreDestroy
    void shutdown() {
        executor.shutdown();
    }

    public static final class Read<T> {

        private final CompletableFuture<T> future;

        private Read(CompletableFuture<T> future) {
            this.future = future;
        }

        public T get() {
            try {
                return future.join();
            } catch (CompletionException e) {
                if (e.getCause() instanceof RuntimeException cause) {
                    throw cause;
                }
                if (e.getCause() instanceof Error error) {
                    throw error;
                }
                throw e;
            }
        }
    }
}
