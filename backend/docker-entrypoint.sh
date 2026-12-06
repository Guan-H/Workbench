#!/bin/sh
set -eu

export DB_PASSWORD="$(cat /run/secrets/DB_PASSWORD)"
export PRIVATE_SPACE_SETUP_TOKEN="$(cat /run/secrets/PRIVATE_SPACE_SETUP_TOKEN)"
if [ -f /run/secrets/PRIVATE_SPACE_AI_ENCRYPTION_KEY ]; then
    export PRIVATE_SPACE_AI_ENCRYPTION_KEY="$(cat /run/secrets/PRIVATE_SPACE_AI_ENCRYPTION_KEY)"
fi
if [ -f /run/secrets/PRIVATE_SPACE_MAIL_ENCRYPTION_KEY ]; then
    export PRIVATE_SPACE_MAIL_ENCRYPTION_KEY="$(cat /run/secrets/PRIVATE_SPACE_MAIL_ENCRYPTION_KEY)"
fi
if [ -f /run/secrets/PRIVATE_SPACE_HME_GENERATOR_TOKEN ]; then
    export PRIVATE_SPACE_HME_GENERATOR_TOKEN="$(cat /run/secrets/PRIVATE_SPACE_HME_GENERATOR_TOKEN)"
fi
if [ -f /run/secrets/PRIVATE_SPACE_HME_ENCRYPTION_KEY ]; then
    export PRIVATE_SPACE_HME_ENCRYPTION_KEY="$(cat /run/secrets/PRIVATE_SPACE_HME_ENCRYPTION_KEY)"
fi

exec su -m -s /bin/sh privatespace -c \
    'exec java -XX:MaxRAMPercentage=70.0 -Djava.security.egd=file:/dev/urandom -jar /app/app.jar'
