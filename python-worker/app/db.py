from psycopg_pool import ConnectionPool

from app import config

# prepare_threshold=None: tránh lỗi prepared statement khi đi qua pgbouncer/Supabase pooler.
# check:    kiểm tra kết nối trước khi giao ra. Pooler/DB có thể đã cắt kết nối nhàn rỗi (restart, idle timeout);
#           nếu không kiểm tra, job đầu tiên sau đó sẽ nhận kết nối chết và thất bại.
# max_idle: chủ động đóng kết nối nhàn rỗi quá lâu trước khi phía server cắt.
# open=False: mở pool trong lifespan của FastAPI.
pool = ConnectionPool(
    config.DATABASE_URL,
    min_size=config.DB_POOL_MIN_SIZE,
    max_size=config.DB_POOL_MAX_SIZE,
    kwargs={"prepare_threshold": None},
    check=ConnectionPool.check_connection,
    max_idle=300,
    open=False,
)
