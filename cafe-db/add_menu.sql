-- 교내 카페 사전 주문 시스템 - 추가 메뉴 12개
-- schema.sql 로 DB 를 만든 뒤 실행한다. (기본 메뉴 9개는 관리자 프로그램이 처음 실행될 때 자동으로 들어간다)
-- 실행 방법 (둘 중 하나)
--   1) MySQL Workbench에서 이 파일을 열고 번개(Execute) 버튼
--   2) 명령창:  mysql -u root -p --default-character-set=utf8mb4 < add_menu.sql
-- 같은 이름의 메뉴가 이미 있으면 건너뛰므로 여러 번 실행해도 메뉴가 중복으로 들어가지 않는다.
-- 메뉴 이미지는 cafe-db/src/cafe/images/ 의 png 를 쓴다. (MenuImage.java 에 이름이 연결되어 있음)

USE cafe;

INSERT INTO menu (category, name, price, stock, manual_sold_out)
SELECT t.category, t.name, t.price, 30, FALSE
FROM (
    SELECT '커피'      AS category, '에스프레소'     AS name, 2000 AS price
    UNION ALL SELECT '커피',      '콜드브루',       4000
    UNION ALL SELECT '커피',      '카라멜마키아토', 4000
    UNION ALL SELECT '커피',      '돌체라떼',       4300
    UNION ALL SELECT '논커피',    '녹차라떼',       3800
    UNION ALL SELECT '논커피',    '고구마라떼',     3800
    UNION ALL SELECT '에이드/티', '자몽에이드',     3800
    UNION ALL SELECT '에이드/티', '청포도에이드',   3800
    UNION ALL SELECT '에이드/티', '캐모마일티',     3000
    UNION ALL SELECT '에이드/티', '얼그레이티',     3000
    UNION ALL SELECT '디저트',    '치즈케이크',     4500
    UNION ALL SELECT '디저트',    '초코쿠키',       2000
) AS t
WHERE NOT EXISTS (SELECT 1 FROM menu m WHERE m.name = t.name);
