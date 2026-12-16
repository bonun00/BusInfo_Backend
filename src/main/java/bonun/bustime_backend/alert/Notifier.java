package bonun.bustime_backend.alert;

/**
 * 장애 알림을 보내는 창구.
 * 지금은 Discord로 보내지만, 채널을 바꿀 때(사내 메신저, SMS 등)는 구현체만 바꾸면 된다.
 * 테스트에서는 보낸 메시지를 모으는 가짜로 바꿔 끼운다.
 */
public interface Notifier {

	void send(String message);
}
