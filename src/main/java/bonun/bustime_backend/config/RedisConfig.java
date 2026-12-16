package bonun.bustime_backend.config;

import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisPassword;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.serializer.GenericJackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.Jackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.StringRedisSerializer;

import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;

import bonun.bustime_backend.dto.ArrivalInfo;

// 도착 정보 캐시와 일일 호출 수를 저장하는 Redis 연결. 값은 JSON으로 저장한다
@Configuration
public class RedisConfig {

	@Bean
	public LettuceConnectionFactory redisConnectionFactory(
		@Value("${spring.data.redis.host}") String host,
		@Value("${spring.data.redis.port}") int port,
		@Value("${spring.data.redis.password:}") String password
	) {
		RedisStandaloneConfiguration conf = new RedisStandaloneConfiguration();
		conf.setHostName(host);
		conf.setPort(port);
		// 비밀번호가 있는 managed Redis는 ACL 사용자 default로 접속한다
		if (password != null && !password.isBlank()) {
			conf.setUsername("default");
			conf.setPassword(RedisPassword.of(password));
		}
		conf.setDatabase(0);
		return new LettuceConnectionFactory(conf);
	}

	// 일일 호출 수 등 범용 값
	@Bean
	public RedisTemplate<String, Object> redisTemplate(LettuceConnectionFactory connectionFactory) {
		RedisTemplate<String, Object> template = new RedisTemplate<>();
		template.setConnectionFactory(connectionFactory);
		template.setKeySerializer(new StringRedisSerializer());
		template.setHashKeySerializer(new StringRedisSerializer());
		template.setValueSerializer(new GenericJackson2JsonRedisSerializer());
		template.setHashValueSerializer(new GenericJackson2JsonRedisSerializer());
		template.afterPropertiesSet();
		return template;
	}

	// 도착 정보 캐시 전용. 값 타입(List<ArrivalInfo>)을 직렬화기에 지정해 두어, 꺼낼 때 형변환 없이 그 타입으로 복원된다
	@Bean
	public RedisTemplate<String, List<ArrivalInfo>> arrivalCacheTemplate(LettuceConnectionFactory connectionFactory,
		ObjectMapper objectMapper) {
		RedisTemplate<String, List<ArrivalInfo>> template = new RedisTemplate<>();
		template.setConnectionFactory(connectionFactory);
		template.setKeySerializer(new StringRedisSerializer());
		template.setValueSerializer(arrivalListSerializer(objectMapper));
		template.afterPropertiesSet();
		return template;
	}

	static Jackson2JsonRedisSerializer<List<ArrivalInfo>> arrivalListSerializer(ObjectMapper objectMapper) {
		JavaType type = objectMapper.getTypeFactory().constructCollectionType(List.class, ArrivalInfo.class);
		return new Jackson2JsonRedisSerializer<>(objectMapper, type);
	}
}
