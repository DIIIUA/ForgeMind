package com.forgemind.app.web

import kotlinx.serialization.json.JsonPrimitive

/** Values are quoted as JSON, never interpolated as executable JavaScript. No page submit. */
object CredentialBrowserScripts {
    const val hasProtectedFields="Boolean(document.querySelector('[data-fm-private]'))"
    const val protectedRects="""JSON.stringify(Array.from(document.querySelectorAll('[data-fm-private],input[type=password]')).map(e=>{const r=e.getBoundingClientRect();return [r.left,r.top,r.right,r.bottom,window.innerWidth];}))"""
    fun fill(origin: String, selector: String, value: String, password: Boolean): String {
        val o=JsonPrimitive(origin);val s=JsonPrimitive(selector);val v=JsonPrimitive(value)
        return """(function(){try{
          if(location.origin!==$o)return 'credential_target_changed';
          const e=document.querySelector($s);
          if(!e || !(e instanceof HTMLInputElement || e instanceof HTMLTextAreaElement) || e.disabled || e.readOnly ||
              !e.getClientRects().length || getComputedStyle(e).visibility==='hidden' ||
              (e instanceof HTMLInputElement && !['text','password','email','tel','url','search','number'].includes(e.type)) ||
              ($password && e.type!=='password'))return 'credential_field_unavailable';
          const setter=Object.getOwnPropertyDescriptor(e instanceof HTMLTextAreaElement?HTMLTextAreaElement.prototype:HTMLInputElement.prototype,'value').set;
          e.setAttribute('data-fm-private','true');e.style.setProperty('-webkit-text-security','disc','important');
          setter.call(e,$v);e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));
          return 'credential_filled';
        }catch(_){return 'credential_field_unavailable';}})()"""
    }
}
