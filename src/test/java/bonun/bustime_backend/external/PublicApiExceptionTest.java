package bonun.bustime_backend.external;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PublicApiExceptionTest {

	@ParameterizedTest(name = "코드 {0}은 재시도로 해결되지 않는 에러")
	@ValueSource(strings = {"10", "12", "20", "22", "29", "30", "31"})
	void fatalCodes(String code) {
		assertThat(new PublicApiException(code, "").isFatal()).isTrue();
	}

	@ParameterizedTest(name = "코드 {0}은 재시도 대상")
	@ValueSource(strings = {"01", "04", "05", "23", "99", "EMPTY", "NOT_JSON"})
	void retryableCodes(String code) {
		assertThat(new PublicApiException(code, "").isFatal()).isFalse();
	}
}
