/* Copyright (c) 2026 vesoft inc. All rights reserved.
 *
 * This source code is licensed under Apache 2.0 License.
 */

package com.vesoft.nebula.driver.graph.net;

import com.google.protobuf.ByteString;
import com.vesoft.nebula.driver.graph.data.HostAddress;
import com.vesoft.nebula.driver.graph.data.StreamingResultSet;
import com.vesoft.nebula.driver.graph.data.StreamingResultSetTest;
import com.vesoft.nebula.driver.graph.exception.IOErrorException;
import com.vesoft.nebula.proto.common.Status;
import com.vesoft.nebula.proto.graph.ExecuteRequest;
import com.vesoft.nebula.proto.graph.ExecuteResponse;
import com.vesoft.nebula.proto.graph.GraphServiceGrpc;
import com.vesoft.nebula.proto.graph.StreamingExecuteResponse;
import io.grpc.Server;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.stub.StreamObserver;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.Assert;
import org.junit.Test;

public class GrpcStreamingTest {

    @Test
    public void testActiveStreamBlocksOtherRequestsAndReleasesConnection() throws Exception {
        CountDownLatch continueStream = new CountDownLatch(1);
        Server server = NettyServerBuilder.forPort(0)
                .addService(new GraphServiceGrpc.GraphServiceImplBase() {
                    @Override
                    public void streamingExecute(
                            ExecuteRequest request,
                            StreamObserver<StreamingExecuteResponse> observer) {
                        observer.onNext(StreamingResultSetTest.metadata());
                        if ("BLOCK".equals(request.getStmt().toStringUtf8())) {
                            return;
                        }
                        try {
                            continueStream.await(3, TimeUnit.SECONDS);
                            observer.onNext(StreamingResultSetTest.batch(7));
                            observer.onNext(StreamingResultSetTest.successFinal());
                            observer.onCompleted();
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            observer.onError(e);
                        }
                    }

                    @Override
                    public void execute(ExecuteRequest request,
                                        StreamObserver<ExecuteResponse> observer) {
                        observer.onNext(ExecuteResponse.newBuilder()
                                .setStatus(Status.newBuilder()
                                        .setCode(ByteString.copyFromUtf8("00000")))
                                .build());
                        observer.onCompleted();
                    }
                })
                .build()
                .start();
        GrpcConnection connection = new GrpcConnection();
        try {
            NebulaClient.Builder builder = NebulaClient.builder(
                    "127.0.0.1:" + server.getPort(), "user")
                    .withRequestTimeoutMills(3000);
            connection.open(new HostAddress("127.0.0.1", server.getPort()), builder);
            final StreamingResultSet result = connection.streamingExecute(1, "RETURN 7", 3000);
            Assert.assertTrue(connection.hasActiveStream());
            try {
                connection.execute(1, "RETURN 8", 1000);
                Assert.fail("execute should reject an active streaming result");
            } catch (IOErrorException expected) {
                Assert.assertTrue(expected.getMessage().contains("unread streaming result"));
            }

            continueStream.countDown();
            Assert.assertEquals(7L, result.next().get("x").asLong());
            Assert.assertFalse(result.hasNext());
            Assert.assertFalse(connection.hasActiveStream());
            Assert.assertEquals("00000", connection.execute(1, "RETURN 8", 1000)
                    .getStatus().getCode().toStringUtf8());

            StreamingResultSet blocked = connection.streamingExecute(1, "BLOCK", 3000);
            ExecutorService executor = Executors.newSingleThreadExecutor();
            try {
                Future<Boolean> waiting = executor.submit(blocked::hasNext);
                Thread.sleep(100);
                Assert.assertFalse(waiting.isDone());
                blocked.close();
                Assert.assertFalse(waiting.get(1, TimeUnit.SECONDS));
                Assert.assertFalse(connection.hasActiveStream());
            } finally {
                executor.shutdownNow();
            }
        } finally {
            continueStream.countDown();
            connection.close();
            server.shutdownNow();
            server.awaitTermination(3, TimeUnit.SECONDS);
        }
    }
}
