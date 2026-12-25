package main

import (
	"bufio"
	"context"
	"encoding/json"
	"errors"
	"log"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	amcore "github.com/SyngUp/amcore-hiro-go"
	"github.com/SyngUp/amcore-hiro-go/download"
)

type config struct {
	StateDir string `json:"stateDir"`
}

type request struct {
	ID     int             `json:"id"`
	Method string          `json:"method"`
	Params json.RawMessage `json:"params"`
}

type rpcError struct {
	Code    string `json:"code"`
	Message string `json:"message"`
}

type response struct {
	ID     int       `json:"id"`
	OK     bool      `json:"ok"`
	Result any       `json:"result,omitempty"`
	Error  *rpcError `json:"error,omitempty"`
}

type helper struct {
	mgr            *amcore.Manager
	mu             sync.Mutex
	pendingLoginID string
	pendingAccount string
}

func main() {
	log.SetFlags(log.Ltime)
	log.SetPrefix("amlogin ")

	in := bufio.NewReader(os.Stdin)
	line, err := in.ReadBytes('\n')
	if err != nil && len(line) == 0 {
		log.Fatal("missing config on stdin")
	}
	var cfg config
	if err := json.Unmarshal(line, &cfg); err != nil {
		log.Fatalf("config: %v", err)
	}
	if strings.TrimSpace(cfg.StateDir) == "" {
		log.Fatal("stateDir is required")
	}

	mgr, err := amcore.Open(filepath.Join(cfg.StateDir, "native"), amcore.ManagerOptions{
		KeyCacheDir:     filepath.Join(cfg.StateDir, "keys"),
		CrossRegionMode: amcore.CrossRegionOff,
	})
	if err != nil {
		log.Fatalf("open native manager: %v", err)
	}
	defer mgr.Close()

	h := &helper{mgr: mgr}
	scanner := bufio.NewScanner(in)
	scanner.Buffer(make([]byte, 64*1024), 1024*1024)
	out := json.NewEncoder(os.Stdout)
	for scanner.Scan() {
		line := strings.TrimSpace(scanner.Text())
		if line == "" {
			continue
		}
		var req request
		if err := json.Unmarshal([]byte(line), &req); err != nil {
			_ = out.Encode(response{ID: 0, OK: false, Error: &rpcError{
				Code: "bad_request", Message: "invalid JSON request"}})
			continue
		}
		result, rpcErr, stop := h.handle(req)
		if rpcErr != nil {
			_ = out.Encode(response{ID: req.ID, OK: false, Error: rpcErr})
		} else {
			_ = out.Encode(response{ID: req.ID, OK: true, Result: result})
		}
		if stop {
			return
		}
	}
	if err := scanner.Err(); err != nil {
		log.Printf("read stdin: %v", err)
	}
}

func (h *helper) handle(req request) (any, *rpcError, bool) {
	switch req.Method {
	case "status":
		return h.status(), nil, false
	case "account":
		return h.accountData(), nil, false
	case "login_start":
		var p struct {
			Username string `json:"username"`
			Password string `json:"password"`
		}
		if err := decode(req.Params, &p); err != nil {
			return nil, err, false
		}
		username := strings.TrimSpace(p.Username)
		if username == "" || p.Password == "" {
			return nil, &rpcError{Code: "credentials", Message: "请输入 Apple ID 和密码"}, false
		}
		ctx, cancel := context.WithTimeout(context.Background(), 120*time.Second)
		defer cancel()
		res, err := h.mgr.StartLogin(ctx, username, p.Password)
		if err != nil {
			return nil, mapError(err), false
		}
		if res.Status == amcore.LoginStatusNeedsTwoStep {
			loginID := firstNonEmpty(res.LoginID, amcore.AccountID(username))
			h.mu.Lock()
			h.pendingLoginID = loginID
			h.pendingAccount = username
			h.mu.Unlock()
			return map[string]any{"status": "2fa", "loginId": loginID}, nil, false
		}
		return h.finishLogin(ctx, username, res)
	case "login_verify":
		var p struct {
			LoginID string `json:"loginId"`
			Code    string `json:"code"`
		}
		if err := decode(req.Params, &p); err != nil {
			return nil, err, false
		}
		code := strings.TrimSpace(p.Code)
		if code == "" {
			return nil, &rpcError{Code: "code", Message: "请输入双重认证验证码"}, false
		}
		h.mu.Lock()
		loginID := strings.TrimSpace(p.LoginID)
		if loginID == "" {
			loginID = h.pendingLoginID
		}
		username := h.pendingAccount
		h.mu.Unlock()
		if loginID == "" {
			return nil, &rpcError{Code: "session_expired", Message: "登录会话已过期，请重新登录"}, false
		}
		ctx, cancel := context.WithTimeout(context.Background(), 120*time.Second)
		defer cancel()
		res, err := h.mgr.SubmitTwoFactor(ctx, loginID, code)
		if err != nil {
			return nil, mapError(err), false
		}
		if res.Status == amcore.LoginStatusNeedsTwoStep {
			return map[string]any{"status": "2fa", "loginId": loginID}, nil, false
		}
		return h.finishLogin(ctx, username, res)
	case "login_cancel":
		var p struct {
			LoginID string `json:"loginId"`
		}
		_ = decode(req.Params, &p)
		h.mu.Lock()
		loginID := strings.TrimSpace(p.LoginID)
		if loginID == "" {
			loginID = h.pendingLoginID
		}
		h.pendingLoginID = ""
		h.pendingAccount = ""
		h.mu.Unlock()
		if loginID != "" {
			h.mgr.CancelLogin(loginID)
		}
		return map[string]any{"ok": true}, nil, false
	case "token":
		var p struct {
			Account string `json:"account"`
			Refresh bool   `json:"refresh"`
		}
		if err := decode(req.Params, &p); err != nil {
			return nil, err, false
		}
		ctx, cancel := context.WithTimeout(context.Background(), 60*time.Second)
		defer cancel()
		tok, err := h.mgr.MediaUserToken(ctx, strings.TrimSpace(p.Account), p.Refresh)
		if err != nil {
			return nil, mapError(err), false
		}
		return tokenResult(tok, ""), nil, false
	case "download":
		var p struct {
			AdamID    string   `json:"adamId"`
			Output    string   `json:"output"`
			Qualities []string `json:"qualities"`
		}
		if err := decode(req.Params, &p); err != nil {
			return nil, err, false
		}
		adamID := strings.TrimSpace(p.AdamID)
		output := strings.TrimSpace(p.Output)
		if adamID == "" || output == "" {
			return nil, &rpcError{Code: "bad_request", Message: "缺少歌曲 ID 或输出路径"}, false
		}
		if len(p.Qualities) == 0 {
			p.Qualities = []string{"atmos", "hires", "lossless"}
		}
		return h.downloadTrack(adamID, output, p.Qualities)
	case "logout":
		h.logout()
		return map[string]any{"ok": true}, nil, false
	case "shutdown":
		return map[string]any{"ok": true}, nil, true
	default:
		return nil, &rpcError{Code: "unsupported", Message: "unknown method: " + req.Method}, false
	}
}

func (h *helper) finishLogin(ctx context.Context, username string, res amcore.LoginResult) (any, *rpcError, bool) {
	selector := strings.TrimSpace(res.LoginID)
	if res.Account != nil && strings.TrimSpace(res.Account.ID) != "" {
		selector = strings.TrimSpace(res.Account.ID)
	}
	if selector == "" {
		h.mu.Lock()
		selector = h.pendingLoginID
		h.mu.Unlock()
	}
	if selector != "" {
		_ = h.mgr.SetDefault(selector)
	}
	tok, err := h.mgr.MediaUserToken(ctx, selector, false)
	if err != nil {
		return nil, mapError(err), false
	}
	h.mu.Lock()
	h.pendingLoginID = ""
	h.pendingAccount = ""
	h.mu.Unlock()
	return tokenResult(tok, username), nil, false
}

func (h *helper) downloadTrack(adamID, output string, qualities []string) (any, *rpcError, bool) {
	client, info, err := h.mgr.Account("")
	if err != nil {
		return nil, mapError(err), false
	}
	if info.ID == "" {
		return nil, &rpcError{Code: "no_account", Message: "尚未登录 Apple ID"}, false
	}
	var lastErr error
	for _, rawQuality := range qualities {
		quality := strings.ToLower(strings.TrimSpace(rawQuality))
		if quality == "" || quality == "high" || quality == "aac" || quality == "efficient" {
			continue
		}
		ctx, cancel := context.WithTimeout(context.Background(), 6*time.Minute)
		result, downloadErr := download.Native(ctx, client, adamID, quality, download.File{
			Path:      output,
			Overwrite: true,
		})
		cancel()
		if downloadErr != nil {
			log.Printf("quality %s unavailable for %s: %v", quality, adamID, downloadErr)
			lastErr = downloadErr
			continue
		}
		selection := result.Selection
		actualQuality := selection.ActualQuality
		if actualQuality == "ec3" {
			actualQuality = "atmos"
		}
		return map[string]any{
			"path":             result.Path,
			"bytes":            result.Bytes,
			"title":            result.Title,
			"requestedQuality": selection.RequestedQuality,
			"actualQuality":    actualQuality,
			"codec":            selection.Codec,
			"sampleRate":       selection.SampleRate,
			"bitDepth":         selection.BitDepth,
			"bitRate":          selection.BitRate,
			"accountId":        info.ID,
			"region":           strings.ToLower(strings.TrimSpace(info.Region)),
		}, nil, false
	}
	message := "Apple Music 可用音质不可用"
	if lastErr != nil {
		message = lastErr.Error()
	}
	return nil, &rpcError{Code: "quality_unavailable", Message: message}, false
}

func (h *helper) status() map[string]any {
	h.mu.Lock()
	pending := h.pendingLoginID != ""
	h.mu.Unlock()
	return map[string]any{
		"ready":        h.mgr.Ready(),
		"accounts":     h.mgr.Accounts(),
		"regions":      h.mgr.Regions(),
		"loginPending": pending,
	}
}

func (h *helper) accountData() map[string]any {
	h.mu.Lock()
	pending := h.pendingLoginID != ""
	h.mu.Unlock()
	out := map[string]any{
		"ready":        h.mgr.Ready(),
		"accounts":     h.mgr.Accounts(),
		"loginPending": pending,
	}
	if !h.mgr.Ready() {
		return out
	}
	ctx, cancel := context.WithTimeout(context.Background(), 25*time.Second)
	defer cancel()
	tok, err := h.mgr.MediaUserToken(ctx, "", false)
	if err == nil {
		out["region"] = strings.ToLower(strings.TrimSpace(tok.Region))
		out["account"] = firstNonEmpty(tok.AccountName, tok.AccountID)
		out["accountId"] = tok.AccountID
		if profile, profileErr := h.mgr.AMPClient().UserProfile(ctx, tok.MusicToken); profileErr == nil {
			out["profile"] = map[string]any{
				"id":                 profile.SocialID,
				"name":               profile.Name,
				"handle":             profile.Handle,
				"avatarUrl":          profile.AvatarURL,
				"subscriptionActive": profile.SubscriptionActive,
			}
		} else {
			out["profileError"] = profileErr.Error()
		}
	} else {
		out["tokenError"] = err.Error()
	}
	if subscription, subErr := h.mgr.SubscriptionStatus(ctx, ""); subErr == nil {
		out["subscription"] = subscription
	} else {
		out["subscriptionError"] = subErr.Error()
	}
	return out
}

func (h *helper) logout() {
	for _, account := range h.mgr.Accounts() {
		_ = h.mgr.RemoveAccount(account.ID)
	}
	_ = h.mgr.SetDefault("")
	h.mu.Lock()
	h.pendingLoginID = ""
	h.pendingAccount = ""
	h.mu.Unlock()
}

func tokenResult(tok amcore.Token, fallbackAccount string) map[string]any {
	return map[string]any{
		"status":    "ok",
		"token":     tok.MusicToken,
		"region":    strings.ToLower(strings.TrimSpace(tok.Region)),
		"account":   firstNonEmpty(tok.AccountName, fallbackAccount, "Apple Music"),
		"accountId": tok.AccountID,
		"next":      tok.NextRefreshAt.Unix(),
	}
}

func decode(raw json.RawMessage, dst any) *rpcError {
	if len(raw) == 0 || string(raw) == "null" {
		return nil
	}
	if err := json.Unmarshal(raw, dst); err != nil {
		return &rpcError{Code: "bad_request", Message: "参数格式错误"}
	}
	return nil
}

func mapError(err error) *rpcError {
	switch {
	case errors.Is(err, amcore.ErrInvalidTwoStepCode), errors.Is(err, amcore.ErrTwoFactorCodeRejected):
		return &rpcError{Code: "invalid_code", Message: "验证码错误，请重试"}
	case errors.Is(err, amcore.ErrLoginSessionNotFound):
		return &rpcError{Code: "session_expired", Message: "登录会话已过期，请重新登录"}
	case errors.Is(err, amcore.ErrCredentialsUnusable):
		return &rpcError{Code: "credentials", Message: "Apple ID 或密码无效"}
	case errors.Is(err, amcore.ErrDeviceLimitReached):
		return &rpcError{Code: "device_limit", Message: "该 Apple ID 已达到 10 台设备上限，请先在 Apple 账号中移除旧设备"}
	case errors.Is(err, amcore.ErrAccountLimit):
		return &rpcError{Code: "account_limit", Message: "已达到账号数量上限"}
	case errors.Is(err, amcore.ErrSubscriptionInactive):
		return &rpcError{Code: "subscription", Message: "当前 Apple ID 没有有效的 Apple Music 订阅"}
	case errors.Is(err, amcore.ErrSessionExpired), errors.Is(err, amcore.ErrReauthRequired):
		return &rpcError{Code: "session_expired", Message: "Apple ID 会话已过期，请重新登录"}
	case errors.Is(err, amcore.ErrNoAccount), errors.Is(err, amcore.ErrAccountNotFound):
		return &rpcError{Code: "no_account", Message: "尚未登录 Apple ID"}
	case errors.Is(err, amcore.ErrAuthenticationFailed):
		return &rpcError{Code: "credentials", Message: "Apple ID 登录失败，请检查账号和密码"}
	case errors.Is(err, amcore.ErrTwoFactorRequired):
		return &rpcError{Code: "need_2fa", Message: "需要双重认证"}
	default:
		return &rpcError{Code: "failed", Message: firstNonEmpty(err.Error(), "Apple Music 操作失败")}
	}
}

func firstNonEmpty(values ...string) string {
	for _, v := range values {
		if s := strings.TrimSpace(v); s != "" {
			return s
		}
	}
	return ""
}
