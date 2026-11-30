-- P-01: baseline(sys_policy='protected') 레코드 삭제 방지 (spec §3).
-- 메타데이터 테이블에만 건다. P-02에서 런타임으로 만드는 메타데이터 테이블도 같은 트리거를 붙여야 한다.

CREATE FUNCTION sys_prevent_protected_delete() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF OLD.sys_policy = 'protected' THEN
    RAISE EXCEPTION 'protected record cannot be deleted: %.%', TG_TABLE_NAME, OLD.sys_id
      USING ERRCODE = 'restrict_violation';
  END IF;
  RETURN OLD;
END;
$$;

CREATE TRIGGER "sys_scope_protect_delete" BEFORE DELETE ON "sys_scope"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();
CREATE TRIGGER "sys_glide_object_protect_delete" BEFORE DELETE ON "sys_glide_object"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();
CREATE TRIGGER "sys_db_object_protect_delete" BEFORE DELETE ON "sys_db_object"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();
CREATE TRIGGER "sys_dictionary_protect_delete" BEFORE DELETE ON "sys_dictionary"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();
CREATE TRIGGER "sys_choice_protect_delete" BEFORE DELETE ON "sys_choice"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();
CREATE TRIGGER "sys_number_protect_delete" BEFORE DELETE ON "sys_number"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();
CREATE TRIGGER "sys_properties_protect_delete" BEFORE DELETE ON "sys_properties"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();
CREATE TRIGGER "sys_user_role_protect_delete" BEFORE DELETE ON "sys_user_role"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();
CREATE TRIGGER "sys_user_role_contains_protect_delete" BEFORE DELETE ON "sys_user_role_contains"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();
CREATE TRIGGER "sys_security_acl_protect_delete" BEFORE DELETE ON "sys_security_acl"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();
CREATE TRIGGER "sys_security_acl_role_protect_delete" BEFORE DELETE ON "sys_security_acl_role"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();
