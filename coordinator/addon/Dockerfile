ARG BUILD_FROM
FROM $BUILD_FROM
# cryptography do Alpine (sem compilação no Raspberry Pi); paho-mqtt fixado.
RUN apk add --no-cache python3 py3-pip py3-cryptography \
 && pip3 install --no-cache-dir --break-system-packages paho-mqtt==2.1.0
COPY relapseguard /app/relapseguard
COPY catalog /app/catalog
COPY run.sh /run.sh
RUN chmod a+x /run.sh
CMD ["/run.sh"]
