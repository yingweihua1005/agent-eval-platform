'use strict';
// 读取登录表单控件，凭据只在提交时使用。
const field = id => document.getElementById(id);
field('login').onsubmit=async event=>{
    event.preventDefault();
    field('enter').disabled=true;
    field('error').textContent='';
    try {
        // 密码只用于一次认证，后续由浏览器发送 HttpOnly 会话。
        const auth=btoa(field('account').value+':'+field('password').value);
        const res=await fetch('/auth/login',{method:'POST',headers:{Authorization:'Basic '+auth,'X-AQP':'1'}});
        if (!res.ok) throw Error();
        if (field('account').value==='reviewer' && location.pathname!=='/studio.html') location.replace('/studio.html#review');
        else if (location.pathname==='/' || location.pathname==='/studio.html') location.reload();
        else location.replace('/'+location.hash);
    } catch {
        field('error').textContent='登录失败，请核对账号和本次评测平台口令。';
        field('password').select();
    } finally {field('enter').disabled=false;}
};
