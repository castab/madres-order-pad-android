# Order Pad Station for Docker. compose.yaml runs it; compose.build.yaml builds it from here.
FROM --platform=$BUILDPLATFORM golang:1.27-alpine AS build
WORKDIR /src
COPY go.mod go.sum ./
RUN go mod download
COPY cmd cmd
COPY internal internal
ARG TARGETOS TARGETARCH
ARG VERSION=dev
RUN CGO_ENABLED=0 GOOS=$TARGETOS GOARCH=$TARGETARCH \
	go build -trimpath -ldflags "-s -w -X main.version=$VERSION" -o /orderpad-station ./cmd/orderpad-station && \
	install -d -m 700 /data

# Nothing runs in this stage, so any computer can build it for any other.
FROM alpine:3.25
LABEL org.opencontainers.image.title="Order Pad Station" \
	org.opencontainers.image.description="Keeps the orders and runs the receipt printer for Madres Order Pad" \
	org.opencontainers.image.source="https://github.com/castab/madres-order-pad-android" \
	org.opencontainers.image.licenses="MIT"
# A new volume on /data takes over this folder's owner.
COPY --from=build --chown=10001:10001 /data /data
COPY --from=build /orderpad-station /usr/local/bin/orderpad-station
USER 10001:10001
ENV ORDERPAD_DATA=/data ORDERPAD_LISTEN=:8443
VOLUME /data
EXPOSE 8443
# Asks the running station through its own socket.
HEALTHCHECK --interval=30s --timeout=5s --start-period=20s CMD ["orderpad-station", "access", "status"]
ENTRYPOINT ["orderpad-station"]
CMD ["serve"]
