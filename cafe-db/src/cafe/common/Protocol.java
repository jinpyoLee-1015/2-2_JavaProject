package cafe.common;

import java.util.ArrayList;
import java.util.List;

/** 서버-클라이언트 통신 규약 (한 줄 = 한 메시지, 필드는 '|' 로 구분). */
public final class Protocol {
    public static final int DEFAULT_PORT = 5050;
    /** 주문 1건당 예상 제조 시간(분) */
    public static final int MINUTES_PER_ORDER = 3;
    public static final String SIZE_BASIC = "기본";
    public static final String SIZE_LARGE = "라지";
    public static final int SIZE_UP_PRICE = 500;
    public static final int SHOT_PRICE = 500;
    public static final int MAX_SHOTS = 3;
    public static final int MAX_QTY = 10;
    /** 서버에 동시에 로그인할 수 있는 최대 회원 수 (넘으면 로그인 거절) */
    public static final int MAX_CLIENTS = 50;
    /** 이 시간(분) 동안 회원이 직접 한 요청이 없으면 서버가 접속을 끊는다 (장시간 미사용 자동 로그아웃) */
    public static final int IDLE_TIMEOUT_MINUTES = 30;

    /**
     * 관리자 공지 PUSH (서버 → 로그인한 모든 회원)
     * 형식: PUSH|NOTICE|공지 내용|올린 시각(ms)
     * 지난 공지는 NOTICES 요청으로 받는다. → OK|번호|내용|시각 묶음 (최신 순)
     */
    public static final String PUSH_NOTICE = "NOTICE";
    /** 관리자가 공지를 초기화했을 때 PUSH (회원 화면 공지칸을 비운다). 형식: PUSH|NOTICE_CLEAR */
    public static final String PUSH_NOTICE_CLEAR = "NOTICE_CLEAR";
    /** 회원 화면 공지칸에 보여 줄 최근 공지 개수 */
    public static final int NOTICE_COUNT = 5;

    /**
     * 관리자 개인 메시지 PUSH (서버 → 특정 회원 1명)
     * 형식: PUSH|MESSAGE|메시지 내용
     */
    public static final String PUSH_MESSAGE = "MESSAGE";

    private Protocol() {}

    public static String pack(String... fields) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < fields.length; i++) {
            if (i > 0) sb.append('|');
            String f = fields[i] == null ? "" : fields[i];
            for (int k = 0; k < f.length(); k++) {
                char c = f.charAt(k);
                switch (c) {
                    case '\\': sb.append("\\\\"); break;
                    case '|':  sb.append("\\p"); break;
                    case '\n': sb.append("\\n"); break;
                    case '\r': sb.append("\\r"); break;
                    default:   sb.append(c);
                }
            }
        }
        return sb.toString();
    }

    public static String[] unpack(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '|') {
                out.add(cur.toString());
                cur.setLength(0);
            } else if (c == '\\' && i + 1 < line.length()) {
                char n = line.charAt(++i);
                switch (n) {
                    case 'p': cur.append('|'); break;
                    case 'n': cur.append('\n'); break;
                    case 'r': cur.append('\r'); break;
                    default:  cur.append(n);
                }
            } else {
                cur.append(c);
            }
        }
        out.add(cur.toString());
        return out.toArray(new String[0]);
    }

    /** 사용자 입력 정리: 제어문자 제거 + 앞뒤 공백 제거 */
    /** 학번 자릿수 (숫자만). 학번은 계산하지 않는 '번호'라서 정수가 아니라 문자열로 저장한다. */
    public static final int STUDENT_ID_LENGTH = 10;
    public static final String STUDENT_ID_ERROR = "학번이 올바르지 않습니다. (숫자 " + STUDENT_ID_LENGTH + "자리)";

    /** 학번 형식 확인: 숫자만, 정확히 STUDENT_ID_LENGTH 자리 */
    public static boolean isValidStudentId(String id) {
        return id != null && id.matches("[0-9]{" + STUDENT_ID_LENGTH + "}");
    }

    /** 재고가 이 수 이하이면 '재고 부족' (관리자 경고, 회원 화면 남은 수량 빨간색) */
    public static final int LOW_STOCK = 5;

    /** 주문 요청사항 최대 길이 (예: 연하게, 시럽 추가) */
    public static final int MAX_REQUEST = 50;

    /**
     * 나만의 커스텀 메뉴 (회원이 자주 먹는 메뉴 + 옵션 + 요청사항을 저장해 두고 한 번에 담기/주문)
     *  CUSTOMS                                            → OK|커스텀1|커스텀2|... (커스텀 = CustomMenu.toFields)
     *  CUSTOM_ADD|이름|메뉴번호|사이즈|샷|요청사항           → OK  또는  ERR|사유
     *  CUSTOM_DEL|커스텀번호                                → OK  또는  ERR|사유
     */
    public static final int MAX_CUSTOM_MENUS = 10;

    /**
     * 스탬프: 수령 완료(DONE)된 주문의 음료 1잔당 1개 (디저트는 제외). STAMP_GOAL 개마다 무료 음료 1잔.
     *  STAMPS → OK|지금까지 모은 스탬프 수
     */
    public static final int STAMP_GOAL = 10;
    public static final String STAMP_EXCLUDED_CATEGORY = "디저트";
    public static final int MAX_CUSTOM_TITLE = 20;

    public static String clean(String s) {
        if (s == null) return "";
        return s.replaceAll("[\\p{Cntrl}]", " ").trim();
    }
}
