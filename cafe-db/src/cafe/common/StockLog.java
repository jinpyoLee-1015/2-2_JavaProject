package cafe.common;

/**
 * 재고 변동 기록 한 줄 (DB stock_log 테이블): 언제, 어떤 메뉴가, 왜, 몇 개 바뀌었는지.
 * 재고가 맞지 않을 때 원인을 거슬러 올라가 확인하는 용도.
 */
public class StockLog {

    /** 재고가 바뀐 이유 (DB 에는 영어 코드로 저장) */
    public enum Reason {
        ORDER("주문"),
        CANCEL("주문 취소"),
        ADMIN("관리자 수정"),
        NEW_MENU("메뉴 추가");

        public final String label;

        Reason(String label) { this.label = label; }

        public static Reason fromName(String s) {
            try {
                return valueOf(s);
            } catch (Exception e) {
                return ADMIN;
            }
        }
    }

    public final int no;
    public final int menuId;
    public final String menuName;   // 기록할 때의 메뉴 이름 (메뉴를 지워도 남는다)
    public final int change;        // 변동 수량 (+ 늘어남 / - 줄어듦)
    public final int stockAfter;    // 변동 후 남은 재고
    public final Reason reason;
    public final int orderNo;       // 주문·취소로 바뀐 경우 주문 고유번호 (아니면 0)
    public final int dailyNo;       // 그 주문의 당일 대기번호 (아니면 0)
    public final long time;         // 기록 시각 (ms)

    public StockLog(int no, int menuId, String menuName, int change, int stockAfter, Reason reason,
                    int orderNo, int dailyNo, long time) {
        this.no = no;
        this.menuId = menuId;
        this.menuName = menuName;
        this.change = change;
        this.stockAfter = stockAfter;
        this.reason = reason;
        this.orderNo = orderNo;
        this.dailyNo = dailyNo;
        this.time = time;
    }

    /** 예) +10, -2 */
    public String changeText() {
        return (change > 0 ? "+" : "") + change;
    }
}
