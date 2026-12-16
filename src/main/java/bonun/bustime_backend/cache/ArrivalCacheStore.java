package bonun.bustime_backend.cache;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Component;

import bonun.bustime_backend.dto.ArrivalInfo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

// 정류장별 도착 정보 Redis 캐시. Redis 오류는 예외 대신 miss/실패로 돌려준다.
@Component
@RequiredArgsConstructor
@Slf4j
public class ArrivalCacheStore {

	private static final String KEY_PREFIX = "arrivalInfo:";

	private final RedisTemplate<String, List<ArrivalInfo>> arrivalCacheTemplate;

	public Optional<List<ArrivalInfo>> get(String nodeId) {
		try {
			return Optional.ofNullable(arrivalCacheTemplate.opsForValue().get(key(nodeId)));
		} catch (RuntimeException e) {
			// Redis 장애나 역직렬화 실패(예: 저장 형식이 바뀐 이전 데이터)는 캐시 miss로 처리
			log.warn("Redis 조회 실패 - key={}: {}", key(nodeId), e.toString());
			return Optional.empty();
		}
	}

	public boolean put(String nodeId, List<ArrivalInfo> arrivals, Duration ttl) {
		try {
			arrivalCacheTemplate.opsForValue().set(key(nodeId), arrivals, ttl);
			return true;
		} catch (RuntimeException e) {
			log.warn("Redis 저장 실패 - key={}: {}", key(nodeId), e.toString());
			return false;
		}
	}

	private static String key(String nodeId) {
		return KEY_PREFIX + nodeId;
	}
}
