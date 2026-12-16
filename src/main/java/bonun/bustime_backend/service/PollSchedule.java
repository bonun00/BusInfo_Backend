package bonun.bustime_backend.service;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Component;

/**
 * 정류장별 조회 상태. 스케줄러와 사용자 요청(첫 조회)이 함께 쓴다.
 *
 * - nextPollAt: 다음에 조회할 시각. 한 번이라도 조회한 정류장만 들어 있다.
 * - inFlight: 지금 조회 중인 정류장. 같은 정류장을 두 곳에서 동시에 조회하지 않게 막는다.
 */
@Component
public class PollSchedule {

	private final Map<String, Instant> nextPollAt = new ConcurrentHashMap<>();
	private final Set<String> inFlight = ConcurrentHashMap.newKeySet();

	public Instant nextPollAt(String nodeId) {
		return nextPollAt.getOrDefault(nodeId, Instant.EPOCH);
	}

	public boolean isDue(String nodeId, Instant now) {
		return !nextPollAt(nodeId).isAfter(now);
	}

	// 스케줄러용. 다른 곳에서 조회 중이면 false
	public boolean tryStart(String nodeId) {
		return inFlight.add(nodeId);
	}

	// 사용자 요청용. 서버가 켜진 뒤 한 번도 조회하지 않았고, 지금 조회 중도 아닐 때만 true
	public boolean tryStartFirstPoll(String nodeId) {
		if (nextPollAt.containsKey(nodeId) || !inFlight.add(nodeId)) {
			return false;
		}
		// 자리를 잡는 사이에 다른 곳에서 조회를 끝냈을 수 있다
		if (nextPollAt.containsKey(nodeId)) {
			inFlight.remove(nodeId);
			return false;
		}
		return true;
	}

	// 성공·실패와 상관없이 조회가 끝나면 다음 조회 시각을 정한다
	public void finish(String nodeId, Instant next) {
		nextPollAt.put(nodeId, next);
		inFlight.remove(nodeId);
	}
}
