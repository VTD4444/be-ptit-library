-- Vá DB đang chạy: mỗi bạn đọc chỉ có 1 đánh giá cho mỗi tài liệu.
-- Chạy 1 lần (an toàn khi chạy lại). Nếu đã có bản trùng thì giữ bản sửa gần nhất, xoá các bản cũ hơn.
BEGIN;

DELETE FROM public.reviews r
USING public.reviews newer
WHERE r.user_id = newer.user_id
  AND r.document_id = newer.document_id
  AND (r.updated_at, r.id) < (newer.updated_at, newer.id);

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'uq_reviews_user_document') THEN
        ALTER TABLE public.reviews
            ADD CONSTRAINT uq_reviews_user_document UNIQUE (user_id, document_id);
    END IF;
END $$;

COMMIT;
