package bonun.bustime_backend;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

// 설정이 뜨는지만 확인한다. 스케줄러가 실제 공공 API를 부르지 않게 끈다
@SpringBootTest(properties = "bus.scheduler.enabled=false")
class BusTimeBackendApplicationTests {

	@Test
	void contextLoads() {
	}

}
