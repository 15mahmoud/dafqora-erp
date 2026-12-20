"""Finance regression cases; called by the isolated public HTTP smoke harness."""
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime
from urllib.parse import urlencode
from zoneinfo import ZoneInfo


def run_finance_checks(req, expect, money, need, check, state, nonce, synthetic_password):
    day_route='/finance/reconciliations'
    payments='/finance/supplier-payments'
    date=datetime.now(ZoneInfo('Africa/Cairo')).date().isoformat()

    def path(base, **query):
        return base+'?'+urlencode(query)

    def key(label):
        return nonce+'-finance-'+label

    def setup():
        a, b, clerk, _=need('a','b','clerk','sale')
        supplier=req('GET','/suppliers',token=a['token'])[0]['id']
        day={'branchId':a['branch'],'date':date}
        day_get=path(day_route,**day)
        pay={'branchId':a['branch'],'supplierId':supplier}
        pay_get=path(payments,**pay)
        expect(req('GET',day_get,token=a['token'])['status'],'UNCOUNTED','first reconciliation is uncounted')
        money(req('GET',day_get,token=a['token'])['expectedCash'],50,'existing customer collection reaches drawer')
        money(req('GET',pay_get,token=a['token'])['dueAmount'],100,'expected posted purchase receipts')
        req('GET',day_get,token=clerk,status=403)
        req('GET',pay_get,token=b['token'],status=404)
        req('GET',path(payments,branchId=b['branch'],supplierId=supplier),token=b['token'],status=404)
        expect(req('GET',path(day_route,branchId=b['branch'],date=date),token=b['token'])['status'],'UNCOUNTED',
               'separate tenant cash data')
        state['finance']=(a,day,day_get,pay,pay_get)

    def permissions():
        ((a,day,day_get,pay,pay_get), branch2)=need('finance','branch2')
        email='finance-manager-'+nonce+'@example.test'
        req('POST','/memberships',token=a['token'],body={'email':email,'fullName':'QA Finance Manager',
          'initialPassword':synthetic_password,'role':'ROLE_BRANCH_MANAGER','defaultBranchId':a['branch'],
          'branchIds':[a['branch']]},status=201)
        manager=req('POST','/auth/login',body={'identifier':email,'password':synthetic_password})['accessToken']
        expect(req('GET',day_get,token=manager)['status'],'UNCOUNTED','assigned manager may view active branch')
        req('GET',path(day_route,branchId=branch2,date=date),token=manager,status=403)
        req('POST',day_route+'/reviews',token=manager,body=day|{'reason':'QA manager cannot review'},
            key=key('manager-review'),status=403)
        req('POST',payments+'/6e4cd591-0cb7-49f8-a987-acf67bac7a05/reversals',token=manager,
            body={'branchId':a['branch'],'reason':'QA manager cannot reverse'},key=key('manager-reverse'),status=403)

    def reconcile():
        ((a,day,day_get,pay,pay_get),)=need('finance')
        observed=day|{'actualCash':48,'actualNonCash':0}
        req('POST',day_route,token=a['token'],body=observed,key=key('missing-reason'),status=400,
            code='RECONCILIATION_REASON_REQUIRED')
        observed|={'reason':'QA two-pound cash difference'}
        first=req('POST',day_route,token=a['token'],body=observed,key=key('count'),status=201)
        expect(first['status'],'DIFFERENCE','variance stays visible')
        money(first['cashDifference'],-2,'actual cash minus ledger cash')
        again=req('POST',day_route,token=a['token'],body=observed,key=key('count'),status=201)
        expect(first['entries'][0]['id'],again['entries'][0]['id'],'count replay preserves one record')
        req('POST',day_route,token=a['token'],body=observed|{'actualCash':49},key=key('count'),
            status=409,code='IDEMPOTENCY_KEY_REUSE')
        reviewed=req('POST',day_route+'/reviews',token=a['token'],body=day|{'reason':'Checked QA shortage'},
                     key=key('review'),status=201)
        expect(reviewed['status'],'REVIEWED','owner review preserves variance')
        money(reviewed['cashDifference'],-2,'review does not post or erase a shortage')
        expect(reviewed['entries'][0]['countEventId'],first['entries'][0]['id'],'review points to immutable count')
        req('POST',day_route+'/reviews',token=a['token'],body=day|{'reason':'Duplicate QA review'},
            key=key('review2'),status=409,code='RECONCILIATION_ALREADY_REVIEWED')
        state['finance_count']=True

    def settle_and_reverse():
        _, ((a,day,day_get,pay,pay_get),)=need('finance_count'),need('finance')
        opening='/opening-balances'
        req('POST',opening+'/apply',token=a['token'],body={'branchId':a['branch'],'payables':[
              {'partyId':pay['supplierId'],'amount':25,'reference':'FIN-QA-'+nonce}]},key=key('opening'),status=201)
        money(req('GET',pay_get,token=a['token'])['dueAmount'],125,'Opening AP included in branch due')
        payment=pay|{'amount':20,'method':'CASH'}
        def post_again(_):
            return req('POST',payments,token=a['token'],body=payment,key=key('pay-cash'),status=201)
        with ThreadPoolExecutor(max_workers=2) as pool:
            first, replay=list(pool.map(post_again,[0,1]))
        expect(first['id'],replay['id'],'simultaneous retry generated one cash payment')
        expect(first['direction'],'OUTBOUND','supplier payment direction')
        money(req('GET',pay_get,token=a['token'])['dueAmount'],105,'cash withdrawal applies to payable')
        stale=req('GET',day_get,token=a['token'])
        expect(stale['status'],'STALE','payment requires a recount rather than changing the old record')
        money(stale['expectedCash'],30,'customer cash minus supplier cash')
        req('POST',day_route+'/reviews',token=a['token'],body=day|{'reason':'Stale manual review'},
            key=key('stale-review'),status=409,code='RECONCILIATION_STALE')
        req('POST',payments,token=a['token'],body=pay|{'amount':31,'method':'CASH'},
            key=key('insufficient-cash'),status=409,code='INSUFFICIENT_DRAWER_BALANCE')
        req('POST',payments,token=a['token'],body=pay|{'amount':106,'method':'BANK_TRANSFER'},
            key=key('exceeds-due'),status=409,code='SUPPLIER_PAYMENT_EXCEEDS_DUE')
        electronic=req('POST',payments,token=a['token'],body=pay|{'amount':100,'method':'BANK_TRANSFER'},
                       key=key('pay-bank'),status=201)
        get_opening=path(opening,branchId=a['branch'])
        money(req('GET',get_opening,token=a['token'])['payables'][0]['paidAmount'],20,
              'FIFO allocates payment to purchase receipts then opening payable')
        money(req('GET',day_get,token=a['token'])['expectedNonCash'],-100,'negative electronic net is not clamped')
        reverse=payments+'/'+electronic['id']+'/reversals'
        correction={'branchId':a['branch'],'reason':'QA bank transfer was not executed'}
        reversed_record=req('POST',reverse,token=a['token'],body=correction,key=key('bank-reversal'),status=201)
        expect(reversed_record['reversesPaymentId'],electronic['id'],'compensation references preserved original')
        expect(reversed_record['direction'],'INBOUND','compensation direction')
        expect(req('POST',reverse,token=a['token'],body=correction,key=key('bank-reversal'),status=201)['id'],
               reversed_record['id'],'reversal retry creates no duplicate')
        req('POST',reverse,token=a['token'],body=correction,key=key('bank-reversal2'),status=409,
            code='PAYMENT_ALREADY_REVERSED')
        money(req('GET',get_opening,token=a['token'])['payables'][0]['paidAmount'],0,
              'reversal restores opening obligation')
        money(req('GET',day_get,token=a['token'])['expectedNonCash'],0,'electronic reversal offsets original')
        cash_reversal=payments+'/'+first['id']+'/reversals'
        req('POST',cash_reversal,token=a['token'],body=correction,key=key('cash-reversal'),status=201)
        money(req('GET',day_get,token=a['token'])['expectedCash'],50,'cash reversal restores drawer balance')
        now=req('GET',pay_get,token=a['token'])
        money(now['dueAmount'],125,'original branch supplier due restored')
        expect(len(now['entries']),4,'two original payments and their compensations remain visible')
        expect(next(p for p in now['entries'] if p['id']==first['id'])['reversed'],True,'original marked by its reversal link')
        final=req('POST',day_route,token=a['token'],body=day|{'actualCash':50,'actualNonCash':0,'reason':'QA recount after restored amounts'},
                  key=key('recount'),status=201)
        expect(final['status'],'MATCHED','new count matches accounting')
        expect(len(final['entries']),3,'review and previous count still in history')

    check('finance branch scope and expected customer cash',setup)
    check('finance assigned manager cannot review, reverse, or access another branch',permissions)
    check('finance discrepancy, audit, retry and reviewer handling',reconcile)
    check('finance supplier cash/electronic FIFO payment and reversible audit',settle_and_reverse)
