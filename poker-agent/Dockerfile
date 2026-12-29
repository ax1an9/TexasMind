FROM python:3.11-slim
WORKDIR /app
COPY poker-agent/pyproject.toml poker-agent/README.md ./
COPY poker-agent/config/ config/
COPY poker-common/src/main/proto/poker_agent.proto proto/poker_agent.proto
COPY poker-agent/scripts/ scripts/
COPY poker-agent/src/ src/
RUN pip install --no-cache-dir -i https://mirrors.aliyun.com/pypi/simple/ grpcio-tools \
    && python scripts/generate_proto.py \
    && pip install --no-cache-dir -i https://mirrors.aliyun.com/pypi/simple/ .
EXPOSE 9090
CMD ["python", "-m", "poker_agent.grpc.server", "--config", "config/default.yaml", "--bind", "0.0.0.0:9090"]
