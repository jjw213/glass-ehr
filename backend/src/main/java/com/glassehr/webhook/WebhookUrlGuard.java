package com.glassehr.webhook;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * 웹훅 주소 검사(#204, SSRF 방지). 등록 때와 매 전송 직전에 부른다(DNS 가 나중에 내부 주소로 바뀌는 경우 대비).
 * <ul>
 *   <li>https 만. 사용자 정보(user@)·조각(#) 금지. 길이 500자 이하.</li>
 *   <li>호스트 이름 localhost·*.localhost·*.internal·*.local 거부.</li>
 *   <li>호스트가 가리키는 주소가 하나라도 내부면 거부: 루프백·사설(10/8, 172.16/12, 192.168/16)·링크 로컬(169.254/16,
 *       클라우드 메타데이터 169.254.169.254 포함)·0.0.0.0/8·CGNAT 100.64/10·멀티캐스트·IPv6 ULA fc00::/7·IPv4 매핑 주소.</li>
 * </ul>
 * 전송은 리디렉트를 따라가지 않는다(WebhookTransport).
 */
@Component
public class WebhookUrlGuard {

    static final int MAX_URL = 500;

    /** 호스트 이름 → 주소. 테스트에서 바꾼다. */
    @FunctionalInterface
    interface Resolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    private final Resolver resolver;

    /** 검사를 통과한 원래 URI와, 그 검사에서 확인한 실제 연결 주소. */
    public record CheckedUrl(URI uri, InetAddress address) {
    }

    public WebhookUrlGuard() {
        this(InetAddress::getAllByName);
    }

    WebhookUrlGuard(Resolver resolver) {
        this.resolver = resolver;
    }

    public static class RejectedUrlException extends RuntimeException {
        RejectedUrlException(String message) {
            super(message);
        }
    }

    /** 검사를 통과한 URI. 아니면 {@link RejectedUrlException}(사용자에게 보여 줄 문장). */
    public URI check(String url) {
        return checkForConnection(url).uri();
    }

    /** DNS 재바인딩을 막도록 검사한 주소를 연결 시점까지 함께 돌려준다. */
    public CheckedUrl checkForConnection(String url) {
        if (url == null || url.isBlank() || url.length() > MAX_URL) {
            throw new RejectedUrlException("주소는 1~" + MAX_URL + "자로 적어 주세요");
        }
        URI uri;
        try {
            uri = new URI(url.strip());
        } catch (URISyntaxException e) {
            throw new RejectedUrlException("주소 형식이 올바르지 않아요");
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            throw new RejectedUrlException("https 주소만 등록할 수 있어요");
        }
        if (uri.getRawUserInfo() != null || uri.getRawFragment() != null) {
            throw new RejectedUrlException("주소에 사용자 정보나 # 조각을 넣을 수 없어요");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new RejectedUrlException("주소에 호스트가 없어요");
        }
        String h = host.toLowerCase(Locale.ROOT);
        if (h.startsWith("[") && h.endsWith("]")) {
            h = h.substring(1, h.length() - 1);
        }
        if (h.equals("localhost") || h.endsWith(".localhost") || h.endsWith(".internal") || h.endsWith(".local")) {
            throw new RejectedUrlException("내부 주소로는 보낼 수 없어요");
        }
        InetAddress[] addresses;
        try {
            addresses = resolver.resolve(h);
        } catch (UnknownHostException e) {
            throw new RejectedUrlException("주소의 호스트를 찾을 수 없어요");
        }
        if (addresses == null || addresses.length == 0) {
            throw new RejectedUrlException("주소의 호스트를 찾을 수 없어요");
        }
        for (InetAddress a : addresses) {
            if (isInternal(a)) {
                throw new RejectedUrlException("내부(사설·루프백·메타데이터) 주소로는 보낼 수 없어요");
            }
        }
        return new CheckedUrl(uri, addresses[0]);
    }

    static boolean isInternal(InetAddress a) {
        if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress()
                || a.isMulticastAddress()) {
            return true;
        }
        byte[] b = a.getAddress();
        if (a instanceof Inet4Address) {
            int b0 = b[0] & 0xff;
            int b1 = b[1] & 0xff;
            // 0.0.0.0/8(이 네트워크), 100.64.0.0/10(CGNAT), 192.0.0.0/24(IETF), 198.18.0.0/15(벤치마크), 240/4(예약)
            return b0 == 0 || (b0 == 100 && b1 >= 64 && b1 <= 127) || (b0 == 192 && b1 == 0 && (b[2] & 0xff) == 0)
                    || (b0 == 198 && (b1 == 18 || b1 == 19)) || b0 >= 240;
        }
        if (a instanceof Inet6Address) {
            // fc00::/7(ULA)
            if ((b[0] & 0xfe) == 0xfc) {
                return true;
            }
            // IPv4 매핑(::ffff:a.b.c.d)·호환(::a.b.c.d) 주소는 안의 IPv4 로 다시 본다.
            boolean zero10 = true;
            for (int i = 0; i < 10; i++) {
                zero10 &= b[i] == 0;
            }
            if (zero10 && ((b[10] == (byte) 0xff && b[11] == (byte) 0xff) || (b[10] == 0 && b[11] == 0))) {
                try {
                    return isInternal(InetAddress.getByAddress(new byte[] {b[12], b[13], b[14], b[15]}));
                } catch (UnknownHostException e) {
                    return true;
                }
            }
        }
        return false;
    }
}
