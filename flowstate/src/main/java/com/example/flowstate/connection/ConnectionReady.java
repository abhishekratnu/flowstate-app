package com.example.flowstate.connection;

/** Published in the transaction that makes a connection usable again, or deletes it: nothing should wait for it. */
public record ConnectionReady(String name) {
}
