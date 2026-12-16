package bonun.bustime_backend.external;

import java.util.Set;

/**
 * 공공 API가 응답은 줬지만 에러 코드를 담아 보낸 경우.
 * 코드는 공공데이터포털 활용가이드 기준 (포털 에러: returnReasonCode, 제공기관 에러: resultCode).
 * 응답이 비었거나 JSON이 아니면 EMPTY, NOT_JSON 코드를 쓴다.
 */
public class PublicApiException extends RuntimeException {

	// 재시도해도 낫지 않아 사람이 조치해야 하는 코드
	// 10 요청 파라미터 오류(정류장 목록이 고정이라 나오면 코드·설정 버그), 12 서비스 없음/폐기,
	// 20 인증키 누락·접근 거부, 22 일일 한도 초과, 29 차단된 IP, 30 미등록 키, 31 인증키 기한 만료,
	// 01 GW 오류, 04 HTTP 오류, 05 타임아웃, 23 초당 한도 초과는 잠시 뒤 재시도하면 되므로 넣지 않는다
	private static final Set<String> FATAL_CODES = Set.of("10", "12", "20", "22", "29", "30", "31");

	private final String code;

	public PublicApiException(String code, String reason) {
		super("공공 API 에러 code=" + code + ", reason=" + reason);
		this.code = code;
	}

	public String code() {
		return code;
	}

	public boolean isFatal() {
		return FATAL_CODES.contains(code);
	}
}
