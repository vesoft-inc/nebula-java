# Streaming queries

`NebulaClient.streamingExecute` uses the `StreamingExecute` RPC and returns a forward-only
`StreamingResultSet`. The server must implement the current streaming protocol. Some released
graphd versions declare the RPC without handling it, so calling them can wait until the request
deadline instead of returning `UNIMPLEMENTED`. The regular `execute` method remains available.

```java
try (StreamingResultSet result = client.streamingExecute(
        "FOR i IN range(1, 5000) RETURN i")) {
    while (result.hasNext()) {
        ResultSet.Record row = result.next();
        consume(row);
    }
    if (result.getError() != null) {
        throw new RuntimeException("streaming query failed", result.getError());
    }
}
```

The call returns after the first response message. If that message contains metadata, column
information is immediately available. If it is a successful final response, the returned result
has no rows. A server or protocol error in the first message is reported as `IOErrorException`.
Later failures are available from `getError()` after iteration. Rows processed before a failure
are an incomplete result.

The next batch is received only after the current batch is consumed. `rowSize()` therefore returns
`-1`. Final status, cursor, and statistics are available only after a successful final response
followed by a normal end of the RPC.

Use one thread for iteration and metadata access. `close()` may be called from another thread to
cancel a blocked receive and is idempotent. Until the result is fully read or closed, the client
rejects other queries and pings, and `NebulaPool.returnClient` rejects returning the client. The
request deadline covers the whole iteration, including application processing time.
