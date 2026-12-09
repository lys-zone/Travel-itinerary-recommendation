# Elasticsearch 8.13.x + IK 中文分词插件
# IK 安装失败时不让镜像构建失败，后端会回退到 standard 分词 mapping。
ARG ELASTIC_IMAGE=docker.elastic.co/elasticsearch/elasticsearch:8.13.4
FROM ${ELASTIC_IMAGE}

ARG IK_VERSION=8.13.4
ARG IK_BASE_URL=https://get.infini.cloud/elasticsearch/analysis-ik

USER root
RUN bin/elasticsearch-plugin install --batch \
        "${IK_BASE_URL}/${IK_VERSION}" \
    || echo "IK plugin install failed, backend will fall back to standard analyzer"
USER elasticsearch
