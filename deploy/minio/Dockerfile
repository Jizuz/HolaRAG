# MinIO 本地镜像（用官方静态二进制自建）
#
# 为什么不用上游 minio/minio 镜像：本机访问 registry-1.docker.io 不可达，
# 镜像加速器也各有失效（部分层 403 / 拉取挂起）。
# 因此改为下载**官方发布的静态二进制**自建镜像——二进制经官方 sha256sum 校验后才打入镜像，
# 与上游镜像的行为一致（ENTRYPOINT=minio，默认 `server /data`）。
#
# 构建：见同目录 build-local-image.sh
FROM alpine:latest

ARG MINIO_VERSION=RELEASE.2025-04-22T22-12-26Z

COPY minio /usr/local/bin/minio
RUN chmod +x /usr/local/bin/minio \
    && adduser -D -u 1000 minio \
    && mkdir -p /data \
    && chown minio:minio /data

USER minio
ENV MINIO_ROOT_USER=minioadmin \
    MINIO_ROOT_PASSWORD=minioadmin
EXPOSE 9000 9001
ENTRYPOINT ["/usr/local/bin/minio"]
CMD ["server", "/data", "--console-address", ":9001"]
