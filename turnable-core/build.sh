set -e
export PATH=$HOME/code/go/bin:$PATH GOFLAGS=-mod=mod GOTOOLCHAIN=local
cd ~/code/turnable-src/x/*
[ -d .git ] || { git init -q; git add -A; git -c user.name=x -c user.email=x commit -qm upstream; }
if [ ! -f pkg/common/protect.go ]; then cp ~/code/turnable-src/protect.go pkg/common/; python3 -I ~/code/turnable-src/patch.py; fi
go version; go vet ./pkg/common ./pkg/platform/turn
go build -o ~/code/turnable-src/turnable-linux ./cmd
NDK=~/Android/Sdk/ndk/28.2.13676358/toolchains/llvm/prebuilt/linux-x86_64/bin
CGO_ENABLED=1 GOOS=android GOARCH=arm64 CC=$NDK/aarch64-linux-android26-clang go build -trimpath -ldflags "-s -w -checklinkname=0 -extldflags=-Wl,-z,max-page-size=16384 -X github.com/theairblow/turnable/pkg/version.Version=0.10.10-sgram" -o ~/code/turnable-src/libturnable.so ./cmd
git diff --stat; ls -la ~/code/turnable-src
