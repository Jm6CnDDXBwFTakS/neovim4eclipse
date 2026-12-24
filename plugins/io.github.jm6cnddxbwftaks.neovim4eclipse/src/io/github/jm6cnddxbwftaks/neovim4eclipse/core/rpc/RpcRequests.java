// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core.rpc;

import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Sends a msgpack-rpc request and returns a future of the answer: all that
 * {@link MsgpackNeovimApi} needs from the connection.
 *
 * <p>{@link RpcChannel} implements it. A separate interface with one method to implement, so that tests can check
 * which function each API method calls with which arguments, without pipes or threads:
 * {@code NeovimApiTest} passes a lambda that records the call and returns a ready answer.
 */
@FunctionalInterface
public interface RpcRequests {

    /**
     * @see RpcChannel#request(String, Object...)
     */
    CompletableFuture<Object> request(String method, Object... params);

    /**
     * {@link #request(String, Object...)}, and gives {@code answered} the answer once it is here,
     * unless the request failed.
     * {@link RpcChannel} runs it before it reads Neovim's next message; this default, for the
     * tests' lambdas, promises no order.
     *
     * @see RpcChannel#request(Consumer, String, Object...)
     */
    default CompletableFuture<Object> request(Consumer<Object> answered, String method, Object... params) {
        CompletableFuture<Object> answer = request(method, params);
        answer.thenAccept(answered);
        return answer;
    }
}
