package cafe.common;

import java.util.ArrayList;
import java.util.List;

/** 주문(장바구니) 한 줄: 메뉴 + 옵션 + 요청사항 + 수량 */
public class OrderItem {
    public final int menuId;
    public final String name;
    public final String size;
    public final int shots;
    public final int qty;
    public final int unitPrice;
    /** 요청사항 (예: 연하게, 진하게, 얼음 적게, 시럽 추가). 없으면 빈 문자열. 가격에는 영향 없음 */
    public final String request;

    public OrderItem(int menuId, String name, String size, int shots, int qty, int unitPrice) {
        this(menuId, name, size, shots, qty, unitPrice, "");
    }

    public OrderItem(int menuId, String name, String size, int shots, int qty, int unitPrice, String request) {
        this.menuId = menuId;
        this.name = name;
        this.size = size;
        this.shots = shots;
        this.qty = qty;
        this.unitPrice = unitPrice;
        this.request = cleanRequest(request);
    }

    /** 요청사항 정리: 줄바꿈 등 제거, 앞뒤 공백 제거, 최대 길이로 자르기 */
    public static String cleanRequest(String s) {
        String r = Protocol.clean(s);
        return r.length() > Protocol.MAX_REQUEST ? r.substring(0, Protocol.MAX_REQUEST) : r;
    }

    /** 수량만 바꾼 같은 항목 */
    public OrderItem withQty(int newQty) {
        return new OrderItem(menuId, name, size, shots, newQty, unitPrice, request);
    }

    public static int calcUnitPrice(int basePrice, String size, int shots) {
        return basePrice + (Protocol.SIZE_LARGE.equals(size) ? Protocol.SIZE_UP_PRICE : 0)
                + shots * Protocol.SHOT_PRICE;
    }

    public int lineTotal() { return unitPrice * qty; }

    public String optionText() {
        StringBuilder sb = new StringBuilder(size);
        if (shots > 0) sb.append(", 샷 +").append(shots);
        if (!request.isEmpty()) sb.append(", 요청: ").append(request);
        return sb.toString();
    }

    public String summary() { return name + "(" + optionText() + ") x" + qty; }

    public boolean sameAs(OrderItem o) {
        return menuId == o.menuId && size.equals(o.size) && shots == o.shots && request.equals(o.request);
    }

    public String pack() {
        return Protocol.pack(String.valueOf(menuId), name, size, String.valueOf(shots),
                String.valueOf(qty), String.valueOf(unitPrice), request);   // 마지막 칸 = 요청사항
    }

    public static OrderItem unpack(String s) {
        String[] f = Protocol.unpack(s);
        return new OrderItem(Integer.parseInt(f[0]), f[1], f[2], Integer.parseInt(f[3]),
                Integer.parseInt(f[4]), Integer.parseInt(f[5]), f.length > 6 ? f[6] : "");   // 예전 형식(6칸)도 읽음
    }

    public static String packList(List<OrderItem> items) {
        String[] arr = new String[items.size()];
        for (int i = 0; i < arr.length; i++) arr[i] = items.get(i).pack();
        return Protocol.pack(arr);
    }

    public static List<OrderItem> unpackList(String s) {
        List<OrderItem> list = new ArrayList<>();
        if (s == null || s.isEmpty()) return list;
        for (String one : Protocol.unpack(s)) {
            if (!one.isEmpty()) list.add(unpack(one));
        }
        return list;
    }
}
