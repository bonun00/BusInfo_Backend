package bonun.bustime_backend.config;

import java.time.Duration;

import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestTemplate;

@Configuration
public class RestTemplateConfig {

	// JDK HttpClient: 커넥션을 재사용해 TLS 핸드셰이크를 반복하지 않음
	// 읽기 타임아웃: 공공 API 응답이 보통 0.5~2초지만 느릴 때는 5초를 조금 넘겨서(측정 최대 5.25초) 여유 있게 10초.
	// 스케줄러 작업 제한(15초)보다는 짧게 둔다
	@Bean
	public RestTemplate publicApiRestTemplate(RestTemplateBuilder builder) {
		return builder
			.requestFactoryBuilder(ClientHttpRequestFactoryBuilder.jdk())
			.connectTimeout(Duration.ofSeconds(5))
			.readTimeout(Duration.ofSeconds(10))
			.build();
	}
}
