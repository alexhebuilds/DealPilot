let controller;
const labels = {searchNearbyShops:"查门店",listShopVouchers:"查活动",explainVoucherRules:"核对规则",calculateVoucherCost:"算实付",shopHours:"查营业时间",orderStatus:"本人订单查询",favorites:"本人收藏查询"};
new Vue({
  el:"#app",
  data:{
    text:"",busy:false,notice:"",logged:!!sessionStorage.getItem("token"),
    conversation:sessionStorage.getItem("guide:conversation")||crypto.randomUUID(),turns:[],
    examples:["103茶餐厅今天账单168元，用双人餐券能省多少？","附近两公里，两个人总预算180元，有哪些餐厅？","103茶餐厅几点打烊？","查询我的抢券订单"]
  },
  methods:{
    money(value){return (value/100).toFixed(2)},
    reset(){this.turns=[];this.conversation=crypto.randomUUID();sessionStorage.removeItem("guide:conversation");this.notice="";this.text=""},
    cancel(){if(controller)controller.abort()},
    event(turn,block){
      const lines=block.split("\n");
      const type=lines[0].slice(7),data=JSON.parse(lines[1].slice(6));
      if(type==="text")turn.answer+=data;
      if(type==="tool" && labels[data])turn.steps.push(labels[data]);
      if(type==="voucher_card")turn.vouchers.push(data);
      if(type==="shop_card")turn.shops.push(data);
      if(type==="quote")turn.quote=data;
      if(type==="citation")turn.refs.push(data);
      if(type==="degraded")turn.local=true;
      if(type==="error")throw Error(data);
      if(type==="done")turn.done=true;
    },
    async send(){
      if(this.busy||!this.text.trim())return;
      const q=this.text.trim();
      sessionStorage.setItem("guide:conversation",this.conversation);
      this.busy=true;this.notice="";controller=new AbortController();
      let turn;
      try{
        let token=sessionStorage.getItem("token");
        if(!token){
          const auth=await fetch("/api/local-demo/consumer",{method:"POST",headers:{"X-Hmdp-Demo":"demo"},signal:controller.signal});
          if(!auth.ok)throw Error("请先从首页登录");
          const result=await auth.json();
          if(!result.success)throw Error("演示登录未开启，请使用普通账号登录");
          token=result.data;sessionStorage.setItem("token",token);this.logged=true;
        }
        const res=await fetch("/api/guide/chat",{method:"POST",signal:controller.signal,
          headers:{"Content-Type":"application/json",authorization:token},
          body:JSON.stringify({text:q,conversation:this.conversation})});
        if(res.status===401){sessionStorage.removeItem("token");this.logged=false;throw Error("登录已过期，请重新发送")}
        if(res.status===429)throw Error("每分钟最多10次，请稍后再试");
        if(!res.ok)throw Error("导购服务暂不可用");
        if(this.text.trim()===q)this.text="";
        turn={q,steps:[],shops:[],vouchers:[],refs:[],quote:null,answer:"",done:false,local:false};
        this.turns.push(turn);
        const reader=res.body.getReader(),decoder=new TextDecoder();
        let buffer="";
        while(true){
          const {done,value}=await reader.read();
          if(done)break;
          buffer+=decoder.decode(value,{stream:true});
          const blocks=buffer.split("\n\n");
          buffer=blocks.pop();
          for(const block of blocks)this.event(turn,block);
          this.$nextTick(()=>window.scrollTo(0,document.body.scrollHeight));
        }
        if(!turn.done)throw Error("连接中断，请重新提问");
      }catch(e){
        if(turn && !turn.done){
          const index=this.turns.indexOf(turn);
          if(index>=0)this.turns.splice(index,1);
          if(!this.text.trim())this.text=q;
        }
        this.notice=e.name==="AbortError"?"已停止接收回答":e.message;
      }
      finally{this.busy=false;controller=null}
    }
  }
});
