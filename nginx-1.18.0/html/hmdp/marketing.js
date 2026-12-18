const yuan = cents => (Number(cents) / 100).toFixed(2);
function cents(value) {
  const parts = String(value).split(".");
  if (!/^\d{1,7}(\.\d{1,2})?$/.test(String(value))) throw Error("金额最多保留两位小数");
  return Number(parts[0]) * 100 + Number(((parts[1] || "") + "00").slice(0,2));
}
function localDate(days = 0) {
  const d = new Date();
  d.setDate(d.getDate() + days);
  return new Date(d.getTime() - d.getTimezoneOffset() * 60000).toISOString().slice(0,16);
}
async function request(path, body, demo = false) {
  const headers = {"Content-Type":"application/json"};
  const token = (path.startsWith("/merchant/") && sessionStorage.getItem("merchantToken")) || sessionStorage.getItem("token");
  if (token) headers.authorization = token;
  if (demo) headers["X-Hmdp-Demo"] = "demo";
  const res = await fetch("/api" + path, {method:body ? "POST" : "GET", headers,
    body:body ? JSON.stringify(body) : undefined});
  if (res.status === 401) throw Error("请先登录商户账号，或进入本机演示");
  if (!res.ok) throw Error("服务暂不可用，请稍后刷新");
  const json = await res.json();
  if (!json.success) throw Error(json.errorMsg || "操作未完成");
  return json.data;
}
