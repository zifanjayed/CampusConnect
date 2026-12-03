(function(){
  "use strict";
  var latest={};
  var lastRoom="";
  var inFlight=false;
  var style=document.createElement("style");
  style.textContent=".presence-inline{display:inline-flex;align-items:center;gap:.28rem;margin-left:.45rem;color:#5eead4;font-size:.68rem;font-weight:700;white-space:nowrap}.presence-dot{width:6px;height:6px;border-radius:50%;background:#34d399;display:inline-block;box-shadow:0 0 8px rgba(52,211,153,.55)}.thread-head .presence-inline{margin-left:0;margin-top:.25rem;font-size:.75rem}";
  document.head.appendChild(style);
  function roomNow(){
    var send=document.querySelector("[data-messenger-send]");
    var room=send ? (send.getAttribute("data-messenger-send")||"") : "";
    if(room!=="public"&&room.indexOf("group:")!==0){
      var active=document.querySelector("[data-chat-thread].active");
      room=active ? (active.getAttribute("data-chat-thread")||"") : "";
    }
    return room==="public"||room.indexOf("group:")===0?room:"";
  }
  function applyCounts(){
    document.querySelectorAll("[data-chat-thread]").forEach(function(button){
      var room=button.getAttribute("data-chat-thread");
      if(room!=="public"&&room.indexOf("group:")!==0)return;
      var sub=button.querySelector(".t-sub");
      if(!sub)return;
      var count=Number(latest[room]||0);
      var old=sub.querySelector(".presence-inline");
      if(!old){old=document.createElement("span");old.className="presence-inline";sub.appendChild(old);}
      var nextText=" · "+count+" online";if(old.textContent!==nextText)old.textContent=nextText;
    });
    var active=roomNow();
    var head=document.querySelector(".messenger-panel .thread-head");
    if(head&&active){
      var count=Number(latest[active]||0);
      var label=head.querySelector(".presence-inline");
      if(!label){label=document.createElement("span");label.className="presence-inline";head.appendChild(label);}
      var nextHtml='<span class="presence-dot"></span>'+count+' online';if(label.innerHTML!==nextHtml)label.innerHTML=nextHtml;
    }
  }
  function heartbeat(){
    if(inFlight)return;
    var room=roomNow();
    if(!room)return;
    inFlight=true;
    fetch("/api/presence",{method:"POST",credentials:"include",cache:"no-store",headers:{"Content-Type":"application/json"},body:JSON.stringify({room:room})})
      .then(function(response){if(!response.ok)throw new Error("presence unavailable");return response.json();})
      .then(function(data){latest=data.counts||{};lastRoom=room;applyCounts();})
      .catch(function(){})
      .finally(function(){inFlight=false;});
  }
  var observer=new MutationObserver(function(){applyCounts();});
  observer.observe(document.documentElement,{childList:true,subtree:true});
  document.addEventListener("click",function(){setTimeout(heartbeat,80);});
  document.addEventListener("visibilitychange",function(){if(!document.hidden)heartbeat();});
  setInterval(heartbeat,12000);
  setInterval(applyCounts,1500);
  setTimeout(heartbeat,500);
})();