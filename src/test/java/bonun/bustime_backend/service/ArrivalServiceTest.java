package bonun.bustime_backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import bonun.bustime_backend.alert.RefreshHealthMonitor;
import bonun.bustime_backend.cache.ArrivalCacheStore;
import bonun.bustime_backend.config.BusProperties;
import bonun.bustime_backend.dto.ArrivalInfo;
import bonun.bustime_backend.external.ArrivalApiClient;
import bonun.bustime_backend.external.ArrivalItem;
import bonun.bustime_backend.external.DailyCallCounter;
import bonun.bustime_backend.external.PublicApiException;

class ArrivalServiceTest {

	private static final List<ArrivalInfo> ARRIVALS = List.of(new ArrivalInfo("NODE1", "정류장1", "R1", "113",
		"농어촌버스", "일반차량", 120, 3, 1_000L));

	private final ArrivalApiClient apiClient = mock(ArrivalApiClient.class);
	private final ArrivalCacheStore cacheStore = mock(ArrivalCacheStore.class);
	private final DailyCallCounter callCounter = mock(DailyCallCounter.class);
	private final RefreshHealthMonitor healthMonitor = mock(RefreshHealthMonitor.class);
	private final PollSchedule pollSchedule = new PollSchedule();
	private final ExecutorService executor = Executors.newFixedThreadPool(2);

	@BeforeEach
	void setUp() {
		when(callCounter.limitReached(anyLong())).thenReturn(false);
		when(cacheStore.put(anyString(), any(), any())).thenReturn(true);
	}

	@AfterEach
	void tearDown() {
		executor.shutdownNow();
	}

	// 2026-08-25 10:00 (한국 시간)
	private ArrivalService service() {
		return service(Instant.parse("2026-08-25T01:00:00Z"));
	}

	private ArrivalService service(Instant now) {
		BusProperties.Scheduler config = new BusProperties.Scheduler(true, Duration.ofSeconds(60), 6,
			"Asia/Seoul", "06:00", "23:00", 400_000, Duration.ofSeconds(120), Duration.ofSeconds(300), Duration.ofSeconds(10));
		BusProperties properties = new BusProperties(config, List.of(new BusProperties.Stop("정류장1", "NODE1")));
		return new ArrivalService(apiClient, cacheStore,
			new ArrivalEstimator(Set.of("NODE1"), Duration.ofSeconds(120), Duration.ofSeconds(150)), properties,
			Clock.fixed(now, ZoneOffset.UTC), healthMonitor, pollSchedule, callCounter, executor);
	}

	@Test
	void 캐시에_있으면_공공_API를_부르지_않고_그대로_돌려준다() {
		when(cacheStore.get("NODE1")).thenReturn(Optional.of(ARRIVALS));

		assertThat(service().getArrivalInfoByNodeId("NODE1")).isEqualTo(ARRIVALS);
		verifyNoInteractions(apiClient);
	}

	@Test
	void 아직_아무도_조회하지_않은_정류장이면_직접_한_번_조회해_돌려준다() {
		when(cacheStore.get("NODE1")).thenReturn(Optional.empty(), Optional.of(ARRIVALS));
		when(apiClient.fetch("NODE1")).thenReturn(List.of());

		assertThat(service().getArrivalInfoByNodeId("NODE1")).isEqualTo(ARRIVALS);
		verify(apiClient, times(1)).fetch("NODE1");
		assertThat(pollSchedule.isDue("NODE1", Instant.parse("2026-08-25T01:00:30Z"))).isFalse();
	}

	@Test
	void 한_번_조회한_정류장은_캐시가_비어도_다시_부르지_않는다() {
		when(cacheStore.get("NODE1")).thenReturn(Optional.empty());
		when(apiClient.fetch("NODE1")).thenReturn(List.of());
		ArrivalService service = service();

		service.getArrivalInfoByNodeId("NODE1");
		assertThat(service.getArrivalInfoByNodeId("NODE1")).isEmpty();

		verify(apiClient, times(1)).fetch("NODE1");
	}

	@Test
	void 공공_API가_실패해도_빈_목록을_주고_다시_부르지_않는다() {
		when(cacheStore.get("NODE1")).thenReturn(Optional.empty());
		when(apiClient.fetch("NODE1")).thenThrow(new PublicApiException("30", "SERVICE_KEY_IS_NOT_REGISTERED_ERROR"));
		ArrivalService service = service();

		assertThat(service.getArrivalInfoByNodeId("NODE1")).isEmpty();
		assertThat(service.getArrivalInfoByNodeId("NODE1")).isEmpty();

		verify(apiClient, times(1)).fetch("NODE1");
		// 사용자 요청은 다시 부르지 않지만, 스케줄러가 조회 주기보다 일찍(10초 뒤) 다시 조회한다
		assertThat(pollSchedule.isDue("NODE1", Instant.parse("2026-08-25T01:00:10Z"))).isTrue();
	}

	@Test
	void 스케줄러가_이미_조회한_정류장은_캐시가_비어도_부르지_않는다() {
		when(cacheStore.get("NODE1")).thenReturn(Optional.empty());
		pollSchedule.tryStart("NODE1");
		pollSchedule.finish("NODE1", Instant.parse("2026-08-25T01:01:00Z"));

		assertThat(service().getArrivalInfoByNodeId("NODE1")).isEmpty();
		verifyNoInteractions(apiClient);
	}

	@Test
	void 등록되지_않은_정류장은_부르지_않는다() {
		when(cacheStore.get(anyString())).thenReturn(Optional.empty());

		assertThat(service().getArrivalInfoByNodeId("UNKNOWN")).isEmpty();
		verifyNoInteractions(apiClient);
	}

	@Test
	void 운영_시간이_아니면_부르지_않는다() {
		when(cacheStore.get("NODE1")).thenReturn(Optional.empty());

		// 23:30 (한국 시간)
		assertThat(service(Instant.parse("2026-08-25T14:30:00Z")).getArrivalInfoByNodeId("NODE1")).isEmpty();
		verifyNoInteractions(apiClient);
	}

	@Test
	void 일일_호출_한도에_도달하면_부르지_않는다() {
		when(cacheStore.get("NODE1")).thenReturn(Optional.empty());
		when(callCounter.limitReached(anyLong())).thenReturn(true);

		assertThat(service().getArrivalInfoByNodeId("NODE1")).isEmpty();
		verifyNoInteractions(apiClient);
	}

	@Test
	void 오래_걸리면_빈_목록을_주고_조회는_백그라운드에서_끝내_캐시를_채운다() throws Exception {
		CountDownLatch release = new CountDownLatch(1);
		when(cacheStore.get("NODE1")).thenReturn(Optional.empty());
		when(apiClient.fetch("NODE1")).thenAnswer(invocation -> {
			release.await(5, TimeUnit.SECONDS);
			return List.of();
		});
		ArrivalService service = service();
		service.setFirstPollWait(Duration.ofMillis(100));

		assertThat(service.getArrivalInfoByNodeId("NODE1")).isEmpty();
		// 조회 중에 들어온 요청은 기다리지 않고 바로 빈 목록을 받는다
		assertThat(service.getArrivalInfoByNodeId("NODE1")).isEmpty();
		release.countDown();

		verify(cacheStore, timeout(2_000)).put(eq("NODE1"), any(), any());
		verify(apiClient, times(1)).fetch("NODE1");
		verify(apiClient, never()).fetch("UNKNOWN");
	}

	@Test
	void 캐시_저장에_실패하면_갱신_실패로_기록한다() {
		when(apiClient.fetch("NODE1")).thenReturn(List.of());
		when(cacheStore.put(anyString(), any(), any())).thenReturn(false);

		assertThat(service().refresh("NODE1")).isEqualTo(ArrivalService.RefreshResult.FAILED);
		verify(healthMonitor).recordFailure(eq("NODE1"), any(IllegalStateException.class));
		verify(healthMonitor, never()).recordSuccess();
	}

	@Test
	void 캐시_저장에_실패하면_다음_조회에서_값이_그대로여도_다시_저장한다() {
		ArrivalItem bus = new ArrivalItem("NODE1", "정류장1", "R1", "113", "농어촌버스", "일반차량", 300, 5);
		when(apiClient.fetch("NODE1")).thenReturn(List.of(), List.of(bus), List.of(bus));
		when(cacheStore.put(anyString(), any(), any())).thenReturn(true, false, true);
		ArrivalService service = service();

		service.refresh("NODE1");   // 저장 성공
		assertThat(service.refresh("NODE1")).isEqualTo(ArrivalService.RefreshResult.FAILED);   // 버스 등장, 저장 실패
		assertThat(service.refresh("NODE1")).isEqualTo(ArrivalService.RefreshResult.UNCHANGED);   // 값 그대로

		verify(cacheStore, times(3)).put(eq("NODE1"), any(), any());
		verify(healthMonitor, times(2)).recordSuccess();
	}
}
