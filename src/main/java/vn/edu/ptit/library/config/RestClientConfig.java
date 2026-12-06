package vn.edu.ptit.library.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.time.Duration;

@Configuration
public class RestClientConfig {

    @Value("${app.python-worker.base-url:http://localhost:8000}")
    private String pythonWorkerBaseUrl;

    @Value("${app.python-worker.timeout-seconds:30}")
    private int timeoutSeconds;

    @Value("${app.python-worker.interactive-timeout-seconds:4}")
    private int interactiveTimeoutSeconds;

    /** RestClient danh cho tac vu nen/nang (boc tach PDF, rebuild chi muc va mo hinh goi y). */
    @Bean(name = "pythonWorkerRestClient")
    public RestClient pythonWorkerRestClient() {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(3));
        requestFactory.setReadTimeout(Duration.ofSeconds(Math.max(5, timeoutSeconds)));

        return RestClient.builder()
                .baseUrl(pythonWorkerBaseUrl)
                .requestFactory(requestFactory)
                .build();
    }

    /** RestClient timeout ngan danh cho tac vu truc tuyen (tim kiem, goi y, health) de ngat nhanh sang du phong. */
    @Bean(name = "pythonWorkerInteractiveRestClient")
    public RestClient pythonWorkerInteractiveRestClient() {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(2));
        requestFactory.setReadTimeout(Duration.ofSeconds(Math.max(1, interactiveTimeoutSeconds)));

        return RestClient.builder()
                .baseUrl(pythonWorkerBaseUrl)
                .requestFactory(requestFactory)
                .build();
    }
}
