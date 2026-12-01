FROM localstack/localstack:2026.08.3

USER root

# Local/test-only security overlay. Keep the official LocalStack runtime and
# apply fixes already published by Debian and the affected Python packages.
RUN apt-get update \
    && DEBIAN_FRONTEND=noninteractive apt-get upgrade -y \
    && /opt/code/localstack/.venv/bin/python -m pip install --no-cache-dir --upgrade \
        msgpack==1.2.3 \
        pymongo==4.19.0 \
        urllib3==2.8.0 \
    && uv pip install --python /root/.local/share/uv/tools/awscli-local/bin/python \
        urllib3==2.8.0 \
    && sed -i \
        -e 's/^pymongo==4\.18\.1$/pymongo==4.19.0/' \
        -e 's/^urllib3==2\.7\.0$/urllib3==2.8.0/' \
        /opt/code/localstack/requirements-runtime.txt \
    && /opt/code/localstack/.venv/bin/python -m pip check \
    && uv pip check --python /root/.local/share/uv/tools/awscli-local/bin/python \
    && apt-get clean \
    && rm -rf /var/lib/apt/lists/*

COPY s3_persistence.py /opt/scigraphrag/s3_persistence.py
COPY persistent-entrypoint.sh /usr/local/bin/scigraphrag-persistent-entrypoint.sh
COPY init/ready.d/10-restore-s3.sh /etc/localstack/init/ready.d/10-restore-s3.sh

RUN sed -i 's/\r$//' \
        /usr/local/bin/scigraphrag-persistent-entrypoint.sh \
        /etc/localstack/init/ready.d/10-restore-s3.sh \
    && chmod 0555 \
        /usr/local/bin/scigraphrag-persistent-entrypoint.sh \
        /etc/localstack/init/ready.d/10-restore-s3.sh

ENTRYPOINT ["scigraphrag-persistent-entrypoint.sh"]
