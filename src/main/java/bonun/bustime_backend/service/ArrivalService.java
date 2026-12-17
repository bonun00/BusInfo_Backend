package bonun.bustime_backend.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.springframework.stereotype.Service;

import bonun.bustime_backend.alert.RefreshHealthMonitor;
import bonun.bustime_backend.cache.ArrivalCacheStore;
import bonun.bustime_backend.config.BusProperties;
import bonun.bustime_backend.dto.ArrivalInfo;
import bonun.bustime_backend.external.ArrivalApiClient;
import bonun.bustime_backend.external.DailyCallCounter;
import bonun.bustime_backend.service.ArrivalEstimator.Estimate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 정류장별 도착 정보를 제공한다.
 *
 * 공공 API는 스케줄러가 호출한다. 사용자 요청은 캐시만 읽으므로, 요청이 몰려도 공공 API 호출 수는 일정하다.
 * - 스케줄러 갱신: 등록된 정류장을 주기적으로 조회해 도착 예정 시각을 보정하고 캐시에 저장한다.
 * - 사용자 요청: 캐시를 읽는다. 예외로, 서버가 켜진 뒤 아직 아무도 조회하지 않은 정류장이면 그 자리에서 한 번 조회한다.
 *   정류장당 한 번뿐이라 추가 호출은 등록된 정류장 수를 넘지 않는다.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ArrivalService {

	public enum RefreshResult {
		CHANGED, UNCHANGED, FAILED
	}

	private final ArrivalApiClient apiClient;
	private final ArrivalCacheStore cacheStore;
	private final ArrivalEstimator estimator;
	private final BusProperties properties;
	private final Clock clock;
	private final RefreshHealthMonitor healthMonitor;
	private final PollSchedule pollSchedule;
	private final DailyCallCounter callCounter;
	private final ExecutorService arrivalRefreshExecutor;

	// 첫 조회 때 사용자가 기다리는 최대 시간. 넘으면 빈 목록을 주고, 조회는 백그라운드에서 마저 끝나 캐시를 채운다
	private Duration firstPollWait = Duration.ofSeconds(3);

	// 정류장별 마지막 Redis 저장 시각 (값이 그대로여도 TTL 절반이 지나면 다시 저장하기 위해)
	private final Map<String, Instant> lastWrittenAt = new ConcurrentHashMap<>();

	// 캐시에 있으면 그대로 준다. 없으면 빈 목록을 주되, 아직 아무도 조회하지 않은 정류장이면 한 번 직접 조회한다
	public List<ArrivalInfo> getArrivalInfoByNodeId(String nodeId) {
		Optional<List<ArrivalInfo>> cached = cacheStore.get(nodeId);
		if (cached.isPresent()) {
			return cached.get();
		}
		if (!canPollNow(nodeId) || !pollSchedule.tryStartFirstPoll(nodeId)) {
			return List.of();
		}
		log.info("첫 요청, 직접 조회: nodeId={}", nodeId);
		return firstPoll(nodeId);
	}

	private boolean canPollNow(String nodeId) {
		BusProperties.Scheduler config = properties.scheduler();
		return properties.nodeIds().contains(nodeId)
			&& config.isActive(clock)
			&& !callCounter.limitReached(config.dailyCallLimit());
	}

	private List<ArrivalInfo> firstPoll(String nodeId) {
		Future<RefreshResult> future;
		try {
			future = arrivalRefreshExecutor.submit(() -> {
				RefreshResult result = RefreshResult.FAILED;
				try {
					result = refresh(nodeId);
					return result;
				} finally {
					// 실패하면 스케줄러가 곧 다시 조회하도록 짧게 잡는다
					BusProperties.Scheduler config = properties.scheduler();
					Duration wait = result == RefreshResult.FAILED ? config.retryAfterFailure() : config.pollInterval();
					pollSchedule.finish(nodeId, clock.instant().plus(wait));
				}
			});
		} catch (RejectedExecutionException e) {
			pollSchedule.finish(nodeId, clock.instant().plus(properties.scheduler().pollInterval()));
			return List.of();
		}
		try {
			future.get(firstPollWait.toMillis(), TimeUnit.MILLISECONDS);
		} catch (TimeoutException e) {
			log.info("첫 조회가 {}초 안에 끝나지 않아 빈 목록으로 응답: nodeId={}", firstPollWait.toSeconds(), nodeId);
			return List.of();
		} catch (ExecutionException e) {
			return List.of();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return List.of();
		}
		return cacheStore.get(nodeId).orElse(List.of());
	}

	// 테스트에서 기다리는 시간을 줄이기 위해 쓴다
	void setFirstPollWait(Duration firstPollWait) {
		this.firstPollWait = firstPollWait;
	}

	// 공공 API를 조회해 캐시를 갱신한다. 값이 바뀌었거나 마지막 저장 후 TTL 절반이 지났을 때만 Redis에 쓴다.
	// 사용자는 캐시만 읽으므로, 캐시 저장까지 끝나야 성공으로 기록한다 (Redis 장애도 장애 알림으로 잡히도록)
	public RefreshResult refresh(String nodeId) {
		try {
			Instant now = clock.instant();
			Estimate estimate = estimator.estimate(nodeId, apiClient.fetch(nodeId), now);
			logChanges(nodeId, estimate);

			Duration ttl = properties.scheduler().cacheTtl();
			Instant written = lastWrittenAt.get(nodeId);
			boolean expiring = written == null || Duration.between(written, now).compareTo(ttl.dividedBy(2)) >= 0;
			if (estimate.changed() || expiring) {
				if (!cacheStore.put(nodeId, estimate.arrivals(), ttl)) {
					// 바뀐 값을 못 썼으므로 다음 조회에서 값이 그대로여도 다시 쓰게 한다
					lastWrittenAt.remove(nodeId);
					throw new IllegalStateException("Redis 저장 실패");
				}
				lastWrittenAt.put(nodeId, now);
			}
			healthMonitor.recordSuccess();
			return estimate.changed() ? RefreshResult.CHANGED : RefreshResult.UNCHANGED;

		} catch (Exception e) {
			log.warn("도착 정보 갱신 실패 - nodeId={}: {}", nodeId, e.toString());
			healthMonitor.recordFailure(nodeId, e);
			return RefreshResult.FAILED;
		}
	}

	// 실제 오차를 나중에 다시 계산할 수 있도록, 값이 바뀌었을 때만 남긴다
	private void logChanges(String nodeId, Estimate estimate) {
		for (ArrivalEstimator.Change change : estimate.changes()) {
			log.info("도착 정보 변경: nodeId={} route={} type={} arrTime={}s stations={} prevPollAt={} changeAt={}",
				nodeId, change.routeNo(), change.type(), change.arrTime(), change.arrPrevStationCnt(),
				estimate.previousPollAt(), estimate.changeAt());
		}
	}
}
