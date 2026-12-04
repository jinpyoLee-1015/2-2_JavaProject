package cafe.common;

/**
 * 나만의 커스텀 메뉴 한 개: 회원이 자주 먹는 메뉴 + 옵션(사이즈·샷) + 요청사항(얼음 적게, 당도 등)을 이름 붙여 저장한 것.
 * 매번 옵션을 다시 고르지 않고 한 번에 장바구니에 담거나 바로 주문할 수 있다. (DB custom_menus 테이블 한 줄)
 */
public class CustomMenu {
    public final int no;
    public final String title;
    public final int menuId;
    public final String menuName;
    public final String size;
    public final int shots;
    public final String request;

    public CustomMenu(int no, String title, int menuId, String menuName, String size, int shots, String request) {
        this.no = no;
        this.title = title;
        this.menuId = menuId;
        this.menuName = menuName;
        this.size = size;
        this.shots = shots;
        this.request = request == null ? "" : request;
    }

    /** 옵션 설명 (장바구니와 같은 형식) */
    public String optionText() {
        return new OrderItem(menuId, menuName, size, shots, 1, 0, request).optionText();
    }

    public String[] toFields() {
        return new String[] { String.valueOf(no), title, String.valueOf(menuId), menuName, size,
                String.valueOf(shots), request };
    }

    public static CustomMenu fromFields(String[] f) {
        return new CustomMenu(Integer.parseInt(f[0]), f[1], Integer.parseInt(f[2]), f[3], f[4],
                Integer.parseInt(f[5]), f.length > 6 ? f[6] : "");
    }
}
