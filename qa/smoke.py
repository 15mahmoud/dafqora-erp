#!/usr/bin/env python3
"""Independent HTTP acceptance checks for a disposable local Dafqora instance."""
import argparse
from concurrent.futures import ThreadPoolExecutor
from decimal import Decimal
import json
import secrets
import sys
from pathlib import Path
from urllib.error import HTTPError
from urllib.parse import urlencode, urlsplit
from urllib.request import HTTPRedirectHandler, ProxyHandler, Request, build_opener
from uuid import uuid4

class CheckError(Exception):
    pass

class MissingPrerequisite(Exception):
    pass

class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--base-url', default='http://127.0.0.1:8080')
parser.add_argument('--i-am-using-a-disposable-db', action='store_true',
                    help='Required: creates synthetic accounts, branches, and inventory documents.')
parser.add_argument('--finance', action='store_true', help='Run extended finance cases against V14 or later.')
parser.add_argument('--only-core', action='store_true', help='Skip purchase and sales modules.')
parser.add_argument('--json', type=Path, help='Optional output for pass/fail summaries only.')
args = parser.parse_args()
parts = urlsplit(args.base_url)
if not args.i_am_using_a_disposable_db or parts.scheme != 'http' or parts.hostname not in ('localhost', '127.0.0.1', '::1') or parts.username or parts.password or parts.path not in ('', '/') or parts.query or parts.fragment:
    parser.error('Only a confirmed disposable local HTTP instance is allowed.')

root = args.base_url.rstrip('/')
opener = build_opener(ProxyHandler({}), NoRedirect())
results = []
state = {}
run = uuid4().hex[:10]
pw = 'Qa_' + secrets.token_urlsafe(24)
prefix = '/api/v1'

def req(method, route, *, token=None, body=None, key=None, status=200, code=None):
    route = prefix + route
    headers = {'Accept': 'application/json'}
    if body is not None:
        headers['Content-Type'] = 'application/json'
    if token:
        headers['Authorization'] = 'Bearer ' + token
    if key:
        headers['X-Idempotency-Key'] = key
    payload = None if body is None else json.dumps(body, ensure_ascii=False).encode('utf-8')
    request = Request(root + route, data=payload, headers=headers, method=method)
    try:
        with opener.open(request, timeout=15) as response:
            actual, raw = response.status, response.read()
    except HTTPError as e:
        actual, raw = e.code, e.read()
    expected = status if isinstance(status, tuple) else (status,)
    try:
        obj = json.loads(raw, parse_float=Decimal)
    except (json.JSONDecodeError, UnicodeError):
        raise CheckError(f'{method} {route}: expected JSON, status {actual}') from None
    error_code = obj.get('error', {}).get('code', '') if isinstance(obj.get('error', {}), dict) else ''
    if actual not in expected:
        raise CheckError(f'{method} {route}: HTTP {actual} {error_code}, wanted {expected}')
    if not isinstance(obj, dict) or obj.get('success') is not (actual < 300):
        raise CheckError(f'{method} {route}: invalid response envelope')
    if code is not None and error_code != code:
        raise CheckError(f'{method} {route}: error {error_code}, wanted {code}')
    return obj.get('data') if actual < 300 else error_code

def expect(actual, expected, clue):
    if actual != expected:
        raise CheckError(f'{clue}: got {actual!r}, wanted {expected!r}')

def money(actual, expected, clue):
    expect(Decimal(str(actual)), Decimal(str(expected)), clue)

def need(*items):
    if absent := [x for x in items if x not in state]:
        raise MissingPrerequisite(', '.join(absent))
    return tuple(state[x] for x in items)

def check(name, fn):
    try:
        fn()
        status, message = 'PASS', ''
    except MissingPrerequisite as e:
        status, message = 'SKIP', 'Prerequisite not available: ' + str(e)
    except CheckError as e:
        status, message = 'FAIL', str(e)
    except Exception as e:
        status, message = 'FAIL', type(e).__name__
    results.append({'check': name, 'status': status, 'details': message})
    print(f'{status:4} {name}' + (f' :: {message}' if message else ''), flush=True)

def ready(fn):
    need('health')
    fn()

def health():
    expect(req('GET', '/health')['status'], 'UP', 'API health')
    state['health'] = True

def tenant(which):
    email = f'dafqora-qa-{which}-{run}@example.test'
    reg = req('POST', '/auth/register', body={'email': email, 'password': pw, 'fullName': 'QA ' + which}, status=201)
    token = reg['selectionToken']
    expect(reg['requiresTenantSelection'], True, 'registration expected selection session')
    req('GET', '/products', token=token, status=403)
    response = req('POST', '/tenants', token=token, body={'businessNameAr': 'اختبار ' + which + ' ' + run,
                   'businessNameEn': 'QA ' + which + ' ' + run, 'mainBranchNameAr': 'الفرع الرئيسي'}, status=201)
    access = response['accessToken']
    profile = req('GET', '/tenants/current', token=access)
    expect(profile['id'], response['activeTenant']['tenantId'], 'active tenant reference')
    expect(response['activeTenant']['role'], 'ROLE_OWNER', 'onboarded role')
    expect(len(response['accessibleBranches']), 1, 'initial branch count')
    state[which] = dict(email=email, token=access, refresh=response['refreshToken'],
                        tenant=profile['id'], branch=response['accessibleBranches'][0]['id'])

def auth_login():
    (a,) = need('a')
    req('POST', '/auth/login', body={'identifier': a['email'], 'password': 'Not-The-Synthetic-Password'}, status=401, code='INVALID_CREDENTIALS')
    response = req('POST', '/auth/login', body={'identifier': a['email'], 'password': pw})
    expect(response['activeTenant']['tenantId'], a['tenant'], 'login active tenant')
    next_session = req('POST', '/auth/refresh', body={'refreshToken': response['refreshToken']})
    req('POST', '/auth/logout', token=next_session['accessToken'], body={'refreshToken': next_session['refreshToken']})
    req('POST', '/auth/refresh', body={'refreshToken': next_session['refreshToken']}, status=401)

def branch_and_member():
    (a,) = need('a')
    branch = req('POST', '/branches', token=a['token'], body={'code': 'QA-02', 'nameAr': 'الفرع الثاني', 'mainBranch': False}, status=201)
    email = f'dafqora-qa-clerk-{run}@example.test'
    member = req('POST', '/memberships', token=a['token'], body={'email': email, 'fullName': 'QA clerk',
        'initialPassword': pw, 'role': 'ROLE_CASHIER', 'defaultBranchId': a['branch'], 'branchIds': [a['branch']]}, status=201)
    clerk = req('POST', '/auth/login', body={'identifier': email, 'password': pw})
    token = clerk['accessToken']
    expect([x['id'] for x in req('GET', '/branches', token=token)], [a['branch']], 'allowed branches')
    req('GET', '/branches/' + branch['id'], token=token, status=403)
    req('POST', '/branches', token=token, body={'code': 'QA-03', 'nameAr': 'فرع ممنوع', 'mainBranch': False}, status=403)
    state['branch2'], state['clerk'], state['member'] = branch['id'], token, member['id']

def product():
    (a,) = need('a')
    category = req('POST', '/categories', token=a['token'], body={'nameAr': 'تصنيف اختبار', 'nameEn': 'QA Category'}, status=201)
    params = {'categoryId': category['id'], 'sku': 'QA-' + run, 'barcode': 'BC-' + run, 'nameAr': 'صندوق اختبار',
        'nameEn': 'QA Box', 'unitOfMeasure': 'PIECE', 'allowDecimalQty': False,
        'defaultCostPrice': 20, 'sellingPrice': 30, 'taxRate': 0, 'minStockThreshold': 5}
    product = req('POST', '/products', token=a['token'], body=params, status=201)
    expect(req('GET', '/products/barcode/' + product['barcode'], token=a['token'])['id'], product['id'], 'barcode lookup')
    listed = req('GET', '/products?' + urlencode({'query': 'صندوق اختبار'}), token=a['token'])['items']
    expect([p['id'] for p in listed], [product['id']], 'Arabic catalog search')
    state['product'] = product['id']

def isolation():
    a, b, product = need('a', 'b', 'product')
    req('GET', '/products/' + product, token=b['token'], status=404)
    req('GET', '/branches/' + a['branch'], token=b['token'], status=404)
    expect(req('GET', '/products', token=b['token'])['items'], [], 'tenant B product list')

def balance(branch, qty, *, wac=None):
    a, product = need('a', 'product')
    rows = req('GET', '/inventory/balances?' + urlencode({'branchId': branch}), token=a['token'])
    result = [row for row in rows if row['productId'] == product]
    expect(len(result), 1, 'number of balance rows for SKU')
    money(result[0]['quantityOnHand'], qty, 'stock balance')
    if wac is not None:
        money(result[0]['weightedAvgCost'], wac, 'weighted-average stock cost')

def inventory_receipt():
    a, product = need('a', 'product')
    path = '/inventory/receipt'
    payload = {'branchId': a['branch'], 'productId': product, 'quantity': 10, 'unitCost': 20}
    req('POST', path, token=a['token'], body=payload | {'quantity': 1.5}, key=run+'-deci',
        status=400, code='DECIMAL_QUANTITY_NOT_ALLOWED')
    def apply_receipt(_):
        return req('POST', path, token=a['token'], body=payload, key=run+'-receive')
    with ThreadPoolExecutor(max_workers=2) as parallel:
        initial, again = list(parallel.map(apply_receipt, range(2)))
    expect(initial['id'], again['id'], 'same receipt id on replay')
    req('POST', path, token=a['token'], body=payload | {'quantity': 11}, key=run+'-receive',
        status=409, code='IDEMPOTENCY_KEY_REUSE')
    balance(a['branch'], 10, wac=20)
    state['inventory'] = True

def inventory_transfer():
    a, product, branch2, _ = need('a', 'product', 'branch2', 'inventory')
    payload = {'fromBranchId': a['branch'], 'toBranchId': branch2, 'productId': product, 'quantity': 3}
    move = req('POST', '/inventory/transfer', token=a['token'], body=payload, key=run+'-transfer')
    money(move['outMovement']['balanceAfter'], 7, 'origin transfer balance')
    money(move['inMovement']['balanceAfter'], 3, 'destination transfer balance')
    balance(a['branch'], 7, wac=20)
    balance(branch2, 3, wac=20)
    req('POST', '/inventory/transfer', token=a['token'], body=payload | {'quantity': 8}, key=run+'-transfer-overspend', status=(400,409))
    balance(a['branch'], 7, wac=20)
    balance(branch2, 3, wac=20)
    state['transfer'] = True

def denied_stock_change():
    a, product, clerk, _ = need('a', 'product', 'clerk', 'transfer')
    req('POST', '/inventory/adjustment', token=clerk, body={'branchId': a['branch'], 'productId': product,
         'countedQuantity': 9}, key=run+'-denied-adjustment', status=403)
    balance(a['branch'], 7)

def purchase():
    a, product, _ = need('a', 'product', 'transfer')
    supplier = req('POST', '/suppliers', token=a['token'], body={'nameAr': 'مورد اختبار ' + run,
        'nameEn': 'QA Supplier'}, status=201)
    order = req('POST', '/purchases', token=a['token'], body={'branchId': a['branch'], 'supplierId': supplier['id'],
        'orderNumber': 'PO-' + run, 'lines': [{'productId': product, 'quantity': 5, 'unitCost': 20, 'taxRate': 0}]}, status=201)
    expect(order['status'], 'OPEN', 'new order stage')
    balance(a['branch'], 7)
    path = '/purchases/' + order['id'] + '/receipts'
    payload = {'branchId': a['branch'], 'invoiceNumber': 'PI-' + run, 'lines': [{'lineId': order['lines'][0]['id'], 'quantity': 2}]}
    first = req('POST', path, token=a['token'], body=payload, key=run+'-p1', status=201)
    expect(first['status'], 'PARTIAL', 'partial order stage')
    money(first['lines'][0]['receivedQuantity'], 2, 'quantity after first receipt')
    money(first['receivedTotal'], 40, 'amount received')
    again = req('POST', path, token=a['token'], body=payload, key=run+'-p1', status=201)
    expect(first['receipts'][0]['id'], again['receipts'][0]['id'], 'purchase receipt id replay')
    balance(a['branch'], 9)
    req('POST', path, token=a['token'], body=payload | {'invoiceNumber': 'PI-over-'+run,
        'lines': [{'lineId': order['lines'][0]['id'], 'quantity': 4}]}, key=run+'-p-over', status=409)
    balance(a['branch'], 9)
    second = req('POST', path, token=a['token'], body=payload | {'invoiceNumber': 'PI-final-'+run,
        'lines': [{'lineId': order['lines'][0]['id'], 'quantity': 3}]}, key=run+'-p2', status=201)
    expect(second['status'], 'RECEIVED', 'full order stage')
    balance(a['branch'], 12, wac=20)
    suppliers = req('GET', '/suppliers', token=a['token'])
    if isinstance(suppliers, dict):
        suppliers = suppliers['items']
    row = next(s for s in suppliers if s['id'] == supplier['id'])
    money(row['currentBalance'], 100, 'supplier payable after final receipt')
    state['purchase'] = order['id']

def sale_setup():
    a, product, _ = need('a', 'product', 'transfer')
    response = req('POST', '/sales/customers', token=a['token'], body={'nameAr': 'عميل اختبار ' + run,
        'nameEn': 'QA Customer'}, status=201)
    available = req('GET', '/inventory/balances?' + urlencode({'branchId': a['branch']}), token=a['token'])
    original = next(x['quantityOnHand'] for x in available if x['productId'] == product)
    payload = {'branchId': a['branch'], 'customerId': response['id'],
               'items': [{'productId': product, 'quantity': 4, 'unitPrice': 30}]}
    req('POST', '/sales', token=a['token'], body=payload | {'items': [{'productId': product, 'quantity': int(original) + 1, 'unitPrice': 30}]},
        key=run+'-s-over', status=409, code='INSUFFICIENT_STOCK')
    balance(a['branch'], original)
    sales_before = req('GET', '/sales?' + urlencode({'branchId': a['branch']}), token=a['token'])
    expect(len(sales_before), 0, 'failed sale must not leave a sale document')
    sale = req('POST', '/sales', token=a['token'], body=payload, key=run+'-s1', status=201)
    expect(req('POST', '/sales', token=a['token'], body=payload, key=run+'-s1', status=201)['id'],
           sale['id'], 'sale retry uses one document')
    money(sale['dueAmount'], 120, 'starting receivable')
    balance(a['branch'], original - 4)
    state['sale'], state['beforeSale'] = sale, original

def sale_payment_return():
    a, sale, original = need('a', 'sale', 'beforeSale')
    sale_path = '/sales/' + sale['id']
    payment = {'amount': 50, 'method': 'CASH', 'referenceNote': 'QA cash'}
    paid = req('POST', sale_path+'/payments', token=a['token'], body=payment, key=run+'-pay', status=(200, 201))
    money(paid['dueAmount'], 70, 'partial cash reduces receivable')
    replay = req('POST', sale_path+'/payments', token=a['token'], body=payment, key=run+'-pay', status=(200, 201))
    money(replay['paidAmount'], 50, 'same cash logged once')
    req('POST', sale_path+'/payments', token=a['token'], body=payment | {'amount': 71}, key=run+'-overpay',
        status=409, code='PAYMENT_EXCEEDS_DUE')
    return_payload = {'items': [{'lineId': sale['items'][0]['id'], 'quantity': 1}], 'reason': 'QA sample'}
    returned = req('POST', sale_path+'/returns', token=a['token'], body=return_payload, key=run+'-ret', status=(200, 201))
    money(returned['dueAmount'], 40, 'return reduces receivable and retains cash history')
    money(returned['returnedAmount'], 30, 'return amount')
    req('POST', sale_path+'/returns', token=a['token'], body=return_payload, key=run+'-ret', status=(200, 201))
    req('POST', sale_path+'/returns', token=a['token'], body={'items': [{'lineId': sale['items'][0]['id'], 'quantity': 2}],
        'reason': 'QA unsupported refund'}, key=run+'-refund', status=409, code='CASH_REFUND_REQUIRED')
    balance(a['branch'], original - 3)
    expect(req('GET', sale_path, token=a['token'])['id'], sale['id'], 'sale retrieval')

def module_isolation():
    a, b, purchase_id, sale = need('a', 'b', 'purchase', 'sale')
    req('GET', '/purchases/'+purchase_id+'?'+urlencode({'branchId': a['branch']}), token=b['token'], status=(403,404))
    req('GET', '/sales/'+sale['id'], token=b['token'], status=(403,404))

def revoked_member():
    a, clerk, member = need('a', 'clerk', 'member')
    req('PATCH', '/memberships/'+member+'/status', token=a['token'], body={'active': False})
    req('GET', '/branches', token=clerk, status=401)

check('public readiness probe', health)
check('anonymous business access refused', lambda: ready(lambda: req('GET','/products', status=401)))
check('owner A registration, selection scope, tenant and branch', lambda: ready(lambda: tenant('a')))
check('owner B separate tenant and branch', lambda: ready(lambda: tenant('b')))
check('auth login, refresh, logout', auth_login)
check('branch and staff-role permissions', branch_and_member)
check('catalog create, Arabic search, barcode lookup', product)
check('two synthetic companies cannot see each other', isolation)
check('inventory validation and concurrent duplicate receipt', inventory_receipt)
check('atomic transfer and failed transfer rollback', inventory_transfer)
check('cashier stock-adjustment refusal', denied_stock_change)
if not args.only_core:
    check('purchase partial then final receipts and supplier balance', purchase)
    check('stock-backed sale and duplicate protection', sale_setup)
    check('partial payment, sales return and stock/receivable math', sale_payment_return)
    check('purchase and sale tenant separation', module_isolation)
if args.finance and not args.only_core:
    from finance_checks import run_finance_checks
    run_finance_checks(req,expect,money,need,check,state,run,pw)
check('revoked employee loses access', revoked_member)
counts = {label: sum(x['status']==label for x in results) for label in ('PASS', 'FAIL', 'SKIP')}
print('SUMMARY', ' '.join(f'{x}={y}' for x,y in counts.items()))
if args.json:
    args.json.write_text(json.dumps({'counts': counts, 'checks': results}, ensure_ascii=False, indent=2)+'\n', encoding='utf8')
sys.exit(1 if counts['FAIL'] or counts['SKIP'] else 0)
