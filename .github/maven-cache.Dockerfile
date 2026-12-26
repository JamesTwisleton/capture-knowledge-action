# CI only. Puts the downloads CI has cached where Dockerfile.production's build looks for them, because
# starting from nothing makes Maven Central refuse some of them. Its build context is ~/.m2/repository.
FROM busybox:1.37.0
RUN --mount=type=bind,target=/cached --mount=type=cache,target=/root/.m2 mkdir -p /root/.m2/repository && cp -r /cached/. /root/.m2/repository
