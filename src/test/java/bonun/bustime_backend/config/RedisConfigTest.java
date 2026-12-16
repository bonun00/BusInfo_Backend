package bonun.bustime_backend.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.serializer.Jackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.SerializationException;

import com.fasterxml.jackson.databind.ObjectMapper;

import bonun.bustime_backend.dto.ArrivalInfo;

class RedisConfigTest {

	private final Jackson2JsonRedisSerializer<List<ArrivalInfo>> serializer =
		RedisConfig.arrivalListSerializer(new ObjectMapper());

	@Test
	void 도착_정보_목록을_형변환_없이_같은_타입으로_복원한다() {
		List<ArrivalInfo> arrivals = List.of(new ArrivalInfo("NODE1", "정류장1", "R1", "113", "농어촌버스", "일반차량",
			120, 3, 1_000L));

		List<ArrivalInfo> restored = serializer.deserialize(serializer.serialize(arrivals));

		assertThat(restored).isEqualTo(arrivals);
		assertThat(restored.get(0)).isInstanceOf(ArrivalInfo.class);
	}

	@Test
	void 이전_형식으로_저장된_값은_역직렬화_예외가_난다() {
		// GenericJackson2JsonRedisSerializer가 저장하던 형식 (캐시 저장소는 이 예외를 캐시 miss로 처리한다)
		byte[] legacy = "[\"java.util.ArrayList\",[{\"@class\":\"bonun.bustime_backend.dto.ArrivalInfo\",\"nodeId\":\"NODE1\"}]]"
			.getBytes(StandardCharsets.UTF_8);

		assertThatThrownBy(() -> serializer.deserialize(legacy)).isInstanceOf(SerializationException.class);
	}
}
