package dev.devguard.scan;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import java.util.function.IntConsumer;

final class BoundedBody implements HttpResponse.BodySubscriber<BoundedBody.Body> {
    record Body(byte[] bytes, boolean truncated) {}
    static final class ResponseTooLarge extends IOException {}

    private final CompletableFuture<Body> result = new CompletableFuture<>();
    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    private final int limit;
    private final boolean keepPrefix;
    private final IntConsumer countBytes;
    private Flow.Subscription subscription;
    private boolean stopped;

    BoundedBody(int limit, boolean keepPrefix, IntConsumer countBytes) {
        this.limit = limit;
        this.keepPrefix = keepPrefix;
        this.countBytes = countBytes;
    }

    @Override
    public CompletableFuture<Body> getBody() {
        return result;
    }

    @Override
    public synchronized void onSubscribe(Flow.Subscription subscription) {
        this.subscription = subscription;
        if (stopped) {
            subscription.cancel();
        } else {
            subscription.request(1);
        }
    }

    @Override
    public synchronized void onNext(List<ByteBuffer> buffers) {
        if (stopped) {
            return;
        }
        for (ByteBuffer buffer : buffers) {
            int received = Math.min(buffer.remaining(), limit - bytes.size());
            byte[] chunk = new byte[received];
            buffer.get(chunk);
            bytes.writeBytes(chunk);
            if (countBytes != null) {
                countBytes.accept(received);
            }
            if (buffer.hasRemaining()) {
                stop();
                if (keepPrefix) {
                    result.complete(new Body(bytes.toByteArray(), true));
                } else {
                    result.completeExceptionally(new ResponseTooLarge());
                }
                return;
            }
        }
        subscription.request(1);
    }

    @Override
    public void onError(Throwable error) {
        result.completeExceptionally(error);
    }

    @Override
    public synchronized void onComplete() {
        if (!stopped) {
            result.complete(new Body(bytes.toByteArray(), false));
        }
    }

    synchronized void stop() {
        stopped = true;
        if (subscription != null && !result.isDone()) {
            subscription.cancel();
        }
    }
}
