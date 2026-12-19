package agent.model;

import agent.core.Message;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntUnaryOperator;

import static org.junit.jupiter.api.Assertions.*;

// 重试机制的测试：用一个 JDK 自带的假 HTTP 服务器代替真的 DeepSeek，
// 可以精确控制"前几次失败、第几次成功"，还能数出服务器到底收到了几次请求。
class DeepSeekClientRetryTest {

    // 一段合法的 SSE 响应：一个文本块 + [DONE]。解析完 content 应该是 "hi"
    private static final String SSE_REPLY =
            "data: {\"choices\":[{\"delta\":{\"content\":\"hi\"}}]}\n" +
            "\n" +
            "data: [DONE]\n" +
            "\n";

    private HttpServer server;
    private String baseUrl;
    private final AtomicInteger requestCount = new AtomicInteger();

    // 每个测试用这行决定服务器行为：传入"第 n 次请求"，返回要给的 HTTP 状态码。
    // 默认永远 200（成功）。测试里改成别的来模拟故障。
    private volatile IntUnaryOperator statusForAttempt = n -> 200;

    @BeforeEach
    void startServer() throws IOException {
        // 端口 0 = 让操作系统挑一个空闲端口，避免端口冲突
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", exchange -> {
            int n = requestCount.incrementAndGet();
            int status = statusForAttempt.applyAsInt(n);
            byte[] body = status == 200
                    ? SSE_REPLY.getBytes(StandardCharsets.UTF_8)
                    : ("error " + status).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    // backoffBaseMs=1：退避只有 1/2/4 毫秒，测试跑得快
    private DeepSeekClient client() {
        return new DeepSeekClient("test-key", baseUrl, "test-model", 1);
    }

    @Test
    void retriesOn500ThenSucceeds() throws Exception {
        statusForAttempt = n -> n < 3 ? 500 : 200;
        Message.Assistant reply = client().complete("sys", List.of(new Message.User("hi")), List.of());
        assertEquals("hi", reply.content());
        assertEquals(3, requestCount.get());
    }

    @Test
    void doesNotRetryOn401() {//硬错误不重试，因为是密钥错了，浪费时间
        statusForAttempt = n -> 401;

        assertThrows(Exception.class,
                () -> client().complete("sys", List.of(new Message.User("hi")), List.of()));
        assertEquals(1, requestCount.get());
    }

    @Test
    void givesUpAfterMaxAttempts() {//检测错误重试达到上限
        statusForAttempt = n -> 500;

        assertThrows(Exception.class,
                () -> client().complete("sys", List.of(new Message.User("hi")), List.of()));
        assertEquals(4, requestCount.get());
    }
}
